"""End-to-end tests for the Nomi account / PRO / sync server.

Tests talk to real ephemeral HTTP servers (port 0, temp DB) using urllib.
No third-party dependencies are required: payment tests use the built-in
development mock provider (``pay_mock=True`` with ``dev_mode=True``).

Run from the repo root with::

    python -m unittest discover -s server/tests -v
"""

from __future__ import annotations

import base64
import hashlib
import json
import logging
import os
import re
import sys
import tempfile
import threading
import time
import unittest
import urllib.error
import urllib.request
from datetime import datetime, timedelta, timezone
from pathlib import Path
from typing import Any

REPO_ROOT = Path(__file__).resolve().parents[2]
if str(REPO_ROOT) not in sys.path:
    sys.path.insert(0, str(REPO_ROOT))

import server.nomi_server as nomi_server  # noqa: E402
from server.nomi_server import (  # noqa: E402
    ACTIVITY_BODY_LIMIT,
    Config,
    NomiServer,
    validate_portrait,
)

nomi_logger = logging.getLogger("nomi")

TEST_PBKDF2_ITERATIONS = 20_000
_UNSET = object()

USER_ID_RE = re.compile(r"^u_[0-9a-f]{8}$")
USER_KEYS = {
    "id", "email", "nickname", "signature", "emailVerified", "createdAt", "updatedAt",
    "proActive", "proUntil", "proPlan", "proSource",
}
ACCOUNT_PATHS = "/api/v1/account"


# ---------------------------------------------------------------------------
# HTTP / server harness
# ---------------------------------------------------------------------------


class ApiResponse:
    def __init__(self, status: int, body: Any, headers: dict[str, str], raw: bytes):
        self.status = status
        self.body = body
        self.headers = headers
        self.raw = raw


_OPENER = urllib.request.build_opener(urllib.request.ProxyHandler({}))


def http_request(
    base_url: str,
    method: str,
    path: str,
    *,
    json_body: Any = _UNSET,
    raw_body: Any = None,
    token: str | None = None,
    headers: dict[str, str] | None = None,
) -> ApiResponse:
    request_headers = {"Accept": "application/json"}
    data: bytes | None = None
    if raw_body is not None:
        data = raw_body if isinstance(raw_body, bytes) else raw_body.encode("utf-8")
        request_headers["Content-Type"] = "application/json"
    elif json_body is not _UNSET:
        data = json.dumps(json_body, ensure_ascii=False).encode("utf-8")
        request_headers["Content-Type"] = "application/json"
    if token is not None:
        request_headers["Authorization"] = f"Bearer {token}"
    if headers:
        request_headers.update(headers)
    request = urllib.request.Request(
        base_url + path, data=data, method=method, headers=request_headers
    )
    try:
        with _OPENER.open(request, timeout=20) as response:
            raw = response.read()
            status = response.status
            response_headers = {k.lower(): v for k, v in response.headers.items()}
    except urllib.error.HTTPError as exc:
        raw = exc.read()
        status = exc.code
        response_headers = {k.lower(): v for k, v in exc.headers.items()}
    parsed: Any = None
    if raw and "json" in response_headers.get("content-type", ""):
        parsed = json.loads(raw.decode("utf-8"))
    return ApiResponse(status, parsed, response_headers, raw)


class Harness:
    def __init__(self, params: dict[str, Any], mailer: Any = None, clock: Any = None):
        self.config = Config(**params)
        self.server = NomiServer(self.config, mailer=mailer, clock=clock)
        self.port = self.server.server_address[1]
        self.base_url = f"http://127.0.0.1:{self.port}"
        self._closed = False
        self.thread = threading.Thread(
            target=self.server.serve_forever,
            kwargs={"poll_interval": 0.02},
            name=f"nomi-test-server-{self.port}",
            daemon=True,
        )
        self.thread.start()

    def close(self) -> None:
        if self._closed:
            return
        self._closed = True
        self.server.shutdown()
        self.server.server_close()
        self.thread.join(timeout=10)
        if self.thread.is_alive():
            raise RuntimeError("test server thread did not stop in time")


class FakeClock:
    def __init__(self, start: int = 1_800_000_000_000):
        self.now = start

    def __call__(self) -> int:
        return self.now

    def advance(self, ms: int) -> None:
        self.now += ms


class RecordingMailer:
    def __init__(self) -> None:
        self.sent: list[dict[str, Any]] = []

    def send_code(self, to_email: str, purpose: str, code: str, ttl_seconds: int) -> None:
        self.sent.append(
            {"to": to_email, "purpose": purpose, "code": code, "ttl": ttl_seconds}
        )


class ServerTestCase(unittest.TestCase):
    maxDiff = None

    def setUp(self) -> None:
        self._tmp = tempfile.TemporaryDirectory(prefix="nomi-server-test-")
        self.addCleanup(self._tmp.cleanup)
        self._logger_level = nomi_logger.level
        nomi_logger.setLevel(logging.CRITICAL)
        self.addCleanup(nomi_logger.setLevel, self._logger_level)
        self._harnesses: list[Harness] = []
        self.start_server()

    def tearDown(self) -> None:
        for harness in reversed(self._harnesses):
            harness.close()
        self._harnesses.clear()

    # -- setup helpers -----------------------------------------------------

    def start_server(self, *, mailer: Any = None, clock: Any = None, **overrides: Any) -> Harness:
        params: dict[str, Any] = {
            "host": "127.0.0.1",
            "port": 0,
            "dev_mode": True,
            "code_cooldown_seconds": 0,
            "pbkdf2_iterations": TEST_PBKDF2_ITERATIONS,
            "db_path": Path(self._tmp.name) / f"nomi-{len(self._harnesses)}.db",
        }
        params.update(overrides)
        harness = Harness(params, mailer=mailer, clock=clock)
        self._harnesses.append(harness)
        self.harness = harness
        return harness

    @property
    def server(self) -> NomiServer:
        return self.harness.server

    def api(self, method: str, path: str, **kwargs: Any) -> ApiResponse:
        return http_request(self.harness.base_url, method, path, **kwargs)

    def request_code(self, email: Any, purpose: Any, token: str | None = None) -> ApiResponse:
        return self.api(
            "POST",
            "/api/v1/auth/email-code",
            json_body={"email": email, "purpose": purpose},
            token=token,
        )

    def login_ok(
        self,
        email: str,
        nickname: str | None = None,
        headers: dict[str, str] | None = None,
    ) -> tuple[str, dict[str, Any]]:
        code_response = self.request_code(email, "login")
        self.assertEqual(code_response.status, 200, code_response.body)
        self.assertIn("devCode", code_response.body)
        body: dict[str, Any] = {"email": email, "code": code_response.body["devCode"]}
        if nickname is not None:
            body["nickname"] = nickname
        response = self.api("POST", "/api/v1/auth/login-code", json_body=body, headers=headers)
        self.assertIn(response.status, (200, 201), response.body)
        return response.body["token"], response.body["user"]

    def assert_error(
        self,
        response: ApiResponse,
        status: int,
        code: str | None = None,
        message: str | None = None,
    ) -> None:
        self.assertEqual(response.status, status, response.raw[:500])
        self.assertIsInstance(response.body, dict, response.raw[:500])
        self.assertEqual(
            set(response.body.keys()), {"ok", "code", "error"}, response.body
        )
        self.assertIs(response.body["ok"], False)
        self.assertIsInstance(response.body["code"], str)
        self.assertIsInstance(response.body["error"], str)
        self.assertTrue(response.body["error"])
        if code is not None:
            self.assertEqual(response.body["code"], code, response.body)
        if message is not None:
            self.assertEqual(response.body["error"], message, response.body)

    def assert_user_shape(self, user: dict[str, Any]) -> None:
        self.assertEqual(set(user.keys()), USER_KEYS)
        self.assertRegex(user["id"], USER_ID_RE)
        self.assertEqual(user["email"], user["email"].lower())
        self.assertIs(user["emailVerified"], True)
        self.assertIsInstance(user["proActive"], bool)
        self.assertIsInstance(user["proUntil"], int)
        self.assertIsInstance(user["proPlan"], str)
        self.assertIsInstance(user["proSource"], str)


# ---------------------------------------------------------------------------
# Health, email code, login/auto-register
# ---------------------------------------------------------------------------


class HealthAndLoginTests(ServerTestCase):
    def test_health_dev_mode(self) -> None:
        response = self.api("GET", "/api/v1/health")
        self.assertEqual(response.status, 200)
        body = response.body
        self.assertIs(body["ok"], True)
        self.assertEqual(body["service"], "nomi-account")
        self.assertIs(body["devMode"], True)
        self.assertIn("payConfigured", body)
        self.assertEqual(body["proPlans"]["month"]["amountFen"], 660)
        self.assertEqual(body["proPlans"]["year"]["amountFen"], 6000)
        self.assertEqual(body["maxDevices"], 3)

    def test_email_code_validation_and_dev_code(self) -> None:
        self.assert_error(self.api("POST", "/api/v1/auth/email-code", raw_body="{"), 400, "invalid_json")
        self.assert_error(self.request_code("not-an-email", "login"), 400, "invalid_email")
        self.assert_error(self.request_code("a@b.com", "register"), 400, "invalid_purpose")
        self.assert_error(self.request_code("a@b.com", "reset"), 400, "invalid_purpose")
        ok = self.request_code("Reader@Example.com", "login")
        self.assertEqual(ok.status, 200, ok.body)
        self.assertRegex(ok.body["devCode"], r"^[0-9]{6}$")
        self.assertIsInstance(ok.body["expiresIn"], int)
        reg = self.api(
            "POST", "/api/v1/auth/login-code",
            json_body={"email": "READER@example.com", "code": ok.body["devCode"]},
        )
        self.assertEqual(reg.status, 201, reg.body)
        self.assertEqual(reg.body["user"]["email"], "reader@example.com")

    def test_login_code_auto_registers_then_logs_in(self) -> None:
        code = self.request_code("new@example.com", "login")
        self.assertEqual(code.status, 200)
        self.assert_error(
            self.api(
                "POST", "/api/v1/auth/login-code",
                json_body={"email": "new@example.com", "code": "000000" if code.body["devCode"] != "000000" else "000001"},
            ),
            400, "invalid_code",
        )
        # Code is single use; request a fresh one for the real login.
        fresh = self.request_code("new@example.com", "login")
        first = self.api(
            "POST", "/api/v1/auth/login-code",
            json_body={"email": "new@example.com", "code": fresh.body["devCode"], "nickname": "听雨的人"},
        )
        self.assertEqual(first.status, 201, first.body)
        self.assertIs(first.body["created"], True)
        self.assert_user_shape(first.body["user"])
        self.assertEqual(first.body["user"]["nickname"], "听雨的人")

        again = self.login_ok("new@example.com")
        self.assertRegex(again[0], r"^[A-Za-z0-9_-]{20,}$")
        self.assertEqual(again[1]["id"], first.body["user"]["id"])
        me = self.api("GET", "/api/v1/auth/me", token=again[0])
        self.assertEqual(me.status, 200)
        self.assert_user_shape(me.body["user"])

    def test_password_routes_are_gone(self) -> None:
        for method, path, body in (
            ("POST", "/api/v1/auth/register", {"email": "a@b.com", "code": "123456", "password": "secret123"}),
            ("POST", "/api/v1/auth/login", {"email": "a@b.com", "password": "secret123"}),
            ("POST", "/api/v1/account/password", {"currentPassword": "x", "newPassword": "secret123"}),
            ("POST", "/api/v1/auth/password/reset", {"email": "a@b.com", "code": "123456", "newPassword": "secret123"}),
        ):
            response = self.api(method, path, json_body=body)
            self.assertEqual(response.status, 404, (path, response.body))
            self.assertEqual(response.body["code"], "not_found")

    def test_code_single_use_and_expiry(self) -> None:
        clock = FakeClock()
        self.start_server(clock=clock, code_ttl_seconds=60)
        code = self.request_code("expire@example.com", "login")
        clock.advance(61_000)
        response = self.api(
            "POST", "/api/v1/auth/login-code",
            json_body={"email": "expire@example.com", "code": code.body["devCode"]},
        )
        self.assert_error(response, 400, "invalid_code")

    def test_daily_signup_limit(self) -> None:
        self.start_server(daily_signup_limit=1)
        self.login_ok("first@example.com")
        code = self.request_code("second@example.com", "login")
        self.assert_error(code, 429, "daily_signup_limit")

    def test_mail_not_configured_returns_503(self) -> None:
        self.start_server(mailer=None, dev_mode=False)
        response = self.request_code("x@example.com", "login")
        self.assert_error(response, 503, "mail_not_configured")


class MailerHeaderTests(unittest.TestCase):
    """Sender header must expose the official name, never the mailbox local part."""

    def _message(self, **overrides: Any) -> Any:
        params: dict[str, Any] = {
            "smtp_host": "smtp-relay.brevo.com",
            "smtp_user": "login@example.com",
            "smtp_from": "noreply@example.com",
        }
        params.update(overrides)
        mailer = nomi_server.SmtpMailer(Config(**params))
        return mailer._build_message("user@example.com", "login", "123456", 600)

    def test_from_header_uses_official_display_name(self) -> None:
        # Default: the configured address stays as addr-spec, hidden behind the brand name.
        message = self._message()
        sender = message["From"].addresses[0]
        self.assertEqual(sender.display_name, "NOMI（诺眠）官方")
        self.assertEqual(sender.addr_spec, "noreply@example.com")
        self.assertIn("=?utf-8?", message.as_string().lower())

        # Custom display name.
        custom = self._message(smtp_from_name="诺眠官方")
        self.assertEqual(custom["From"].addresses[0].display_name, "诺眠官方")
        self.assertEqual(custom["From"].addresses[0].addr_spec, "noreply@example.com")

        # "Name <addr>" form in NOMI_SMTP_FROM keeps its own name and address.
        embedded = self._message(smtp_from="客服 <support@example.com>", smtp_from_name="ignored")
        self.assertEqual(embedded["From"].addresses[0].display_name, "客服")
        self.assertEqual(embedded["From"].addresses[0].addr_spec, "support@example.com")

        # Config defaults and environment override.
        self.assertEqual(
            Config.from_env({"NOMI_SMTP_FROM": "noreply@example.com"}).smtp_from_name,
            "NOMI（诺眠）官方",
        )
        self.assertEqual(
            Config.from_env({
                "NOMI_SMTP_FROM": "noreply@example.com",
                "NOMI_SMTP_FROM_NAME": "诺眠官方",
            }).smtp_from_name,
            "诺眠官方",
        )


# ---------------------------------------------------------------------------
# Account management
# ---------------------------------------------------------------------------


class AccountFlowTests(ServerTestCase):
    def test_profile_update_and_email_change(self) -> None:
        token, user = self.login_ok("profile@example.com")
        updated = self.api(
            "POST", "/api/v1/account",
            json_body={"nickname": "夜读", "signature": "慢慢听"},
            token=token,
        )
        self.assertEqual(updated.status, 200, updated.body)
        self.assertEqual(updated.body["user"]["nickname"], "夜读")
        self.assertEqual(updated.body["user"]["signature"], "慢慢听")

        code = self.request_code("changed@example.com", "change_email", token=token)
        self.assertEqual(code.status, 200, code.body)
        changed = self.api(
            "POST", "/api/v1/account/email",
            json_body={"newEmail": "changed@example.com", "code": code.body["devCode"]},
            token=token,
        )
        self.assertEqual(changed.status, 200, changed.body)
        self.assertEqual(changed.body["user"]["email"], "changed@example.com")
        self.assertEqual(self.api("GET", "/api/v1/auth/me", token=token).status, 200)

    def test_delete_account_only_needs_code(self) -> None:
        token, user = self.login_ok("delete@example.com")
        code = self.request_code("delete@example.com", "delete", token=token)
        self.assertEqual(code.status, 200, code.body)
        deleted = self.api(
            "DELETE", "/api/v1/account",
            json_body={"code": code.body["devCode"]},
            token=token,
        )
        self.assertEqual(deleted.status, 200, deleted.body)
        self.assertEqual(self.api("GET", "/api/v1/auth/me", token=token).status, 401)

    def test_logout_invalidates_session(self) -> None:
        token, _ = self.login_ok("logout@example.com")
        self.assertEqual(self.api("POST", "/api/v1/auth/logout", token=token).status, 200)
        self.assertEqual(self.api("GET", "/api/v1/auth/me", token=token).status, 401)

    def test_sync_roundtrip_requires_auth(self) -> None:
        self.assert_error(self.api("GET", "/api/v1/sync"), 401, "unauthorized")
        self.assert_error(
            self.api("PUT", "/api/v1/sync", json_body={"version": 1}),
            401, "unauthorized",
        )
        token, _ = self.login_ok("sync@example.com")
        payload = {"version": 1, "prefs": {"read_theme": "dark"}, "books": {"b1": {"page": 3}}}
        self.assert_error(
            self.api("GET", "/api/v1/sync", token=token),
            403, "pro_required", "该功能为 NOMI PRO 权益，请先开通或兑换会员",
        )
        self.assert_error(
            self.api("PUT", "/api/v1/sync", json_body=payload, token=token),
            403, "pro_required", "该功能为 NOMI PRO 权益，请先开通或兑换会员",
        )

    def test_activity_text_roundtrip_auth_validation_and_delete(self) -> None:
        self.assert_error(self.api("GET", "/api/v1/account/activity"), 401, "unauthorized")
        self.assert_error(
            self.api("PUT", "/api/v1/account/activity", json_body={"favorites": []}),
            401, "unauthorized",
        )
        token, user = self.login_ok("activity@example.com")
        other_token, _ = self.login_ok("activity-other@example.com")
        empty = self.api("GET", "/api/v1/account/activity", token=token)
        self.assertEqual(empty.status, 200, empty.body)
        self.assertEqual(empty.body, {"ok": True, "data": None, "updatedAt": 0})

        payload = {
            "schema": 1,
            "favorites": [{"id": "book-1", "title": "小王子"}],
            "likes": {
                "comments": [{"resourceId": "book-1", "commentId": "c1", "text": "好听"}],
                "collections": [],
            },
            "comments": [{"resourceId": "book-1", "id": "c1", "text": "好听", "rating": 5}],
            "ratings": [{"resourceId": "book-1", "stars": 5}],
            "collections": [],
        }
        put = self.api("PUT", "/api/v1/account/activity", json_body=payload, token=token)
        self.assertEqual(put.status, 200, put.body)
        self.assertIs(put.body["ok"], True)
        self.assertGreater(put.body["updatedAt"], 0)
        compact = json.dumps(payload, ensure_ascii=False, separators=(",", ":"))
        self.assertEqual(put.body["bytes"], len(compact.encode("utf-8")))
        got = self.api("GET", "/api/v1/account/activity", token=token)
        self.assertEqual(got.status, 200, got.body)
        self.assertEqual(got.body["data"], payload)
        self.assertEqual(got.body["updatedAt"], put.body["updatedAt"])
        # Stored as a single text JSON document in user_activity.
        with self.server.db.transaction(immediate=False) as conn:
            row = conn.execute(
                "SELECT data FROM user_activity WHERE user_id = ?", (user["id"],)
            ).fetchone()
        self.assertEqual(row["data"], compact)
        # Another account cannot see this user's activity.
        other = self.api("GET", "/api/v1/account/activity", token=other_token)
        self.assertEqual(other.status, 200, other.body)
        self.assertIsNone(other.body["data"])
        # Subsequent upload replaces the text document.
        updated = {"schema": 1, "favorites": [], "comments": [], "collections": []}
        put2 = self.api("PUT", "/api/v1/account/activity", json_body=updated, token=token)
        self.assertEqual(put2.status, 200, put2.body)
        self.assertEqual(
            self.api("GET", "/api/v1/account/activity", token=token).body["data"], updated
        )
        # Validation: known collection fields must keep their JSON types.
        self.assert_error(
            self.api("PUT", "/api/v1/account/activity", json_body={"favorites": "bad"}, token=token),
            400, "invalid_activity",
        )
        self.assert_error(
            self.api("PUT", "/api/v1/account/activity", json_body={"likes": []}, token=token),
            400, "invalid_activity",
        )
        # Size cap: 256 KiB text JSON.
        huge = {"comments": [{"text": "x" * (ACTIVITY_BODY_LIMIT + 1024)}]}
        self.assert_error(
            self.api("PUT", "/api/v1/account/activity", json_body=huge, token=token),
            413, "payload_too_large",
        )
        # Account deletion removes the stored activity document.
        code = self.request_code("activity@example.com", "delete", token=token)
        self.assertEqual(code.status, 200, code.body)
        deleted = self.api(
            "DELETE", "/api/v1/account",
            json_body={"code": code.body["devCode"]}, token=token,
        )
        self.assertEqual(deleted.status, 200, deleted.body)
        with self.server.db.transaction(immediate=False) as conn:
            count = conn.execute(
                "SELECT COUNT(*) FROM user_activity WHERE user_id = ?", (user["id"],)
            ).fetchone()[0]
        self.assertEqual(count, 0)


# ---------------------------------------------------------------------------
# Devices
# ---------------------------------------------------------------------------


class DeviceTests(ServerTestCase):
    def test_device_limit_and_removal(self) -> None:
        code = self.request_code("dev@example.com", "login")
        r1 = self.api(
            "POST", "/api/v1/auth/login-code",
            json_body={"email": "dev@example.com", "code": code.body["devCode"]},
            headers={"X-Device-Id": "dev-A", "X-Device-Name": "Pixel 8"},
        )
        self.assertEqual(r1.status, 201, r1.body)
        t1 = r1.body["token"]
        for dev in ("dev-B", "dev-C"):
            c = self.request_code("dev@example.com", "login")
            r = self.api(
                "POST", "/api/v1/auth/login-code",
                json_body={"email": "dev@example.com", "code": c.body["devCode"]},
                headers={"X-Device-Id": dev, "X-Device-Name": dev},
            )
            self.assertEqual(r.status, 200, r.body)
        c = self.request_code("dev@example.com", "login")
        blocked = self.api(
            "POST", "/api/v1/auth/login-code",
            json_body={"email": "dev@example.com", "code": c.body["devCode"]},
            headers={"X-Device-Id": "dev-D", "X-Device-Name": "Blocked"},
        )
        self.assert_error(blocked, 403, "device_limit")

        listed = self.api("GET", "/api/v1/account/devices", token=t1, headers={"X-Device-Id": "dev-A"})
        self.assertEqual(listed.status, 200, listed.body)
        self.assertEqual(listed.body["maxDevices"], 3)
        devices = {d["deviceId"]: d for d in listed.body["devices"]}
        self.assertEqual(set(devices), {"dev-A", "dev-B", "dev-C"})
        self.assertIs(devices["dev-A"]["current"], True)
        self.assertEqual(devices["dev-A"]["name"], "Pixel 8")

        self.assert_error(
            self.api("DELETE", "/api/v1/account/devices", json_body={"deviceId": "dev-A"}, token=t1),
            400, "cannot_remove_current",
        )
        removed = self.api("DELETE", "/api/v1/account/devices", json_body={"deviceId": "dev-B"}, token=t1)
        self.assertEqual(removed.status, 200, removed.body)
        listed2 = self.api("GET", "/api/v1/account/devices", token=t1)
        self.assertEqual({d["deviceId"] for d in listed2.body["devices"]}, {"dev-A", "dev-C"})

    def test_new_device_allowed_after_removal(self) -> None:
        self.start_server(max_devices=2)
        token, _ = self.login_ok("one@example.com", headers={"X-Device-Id": "first"})
        c = self.request_code("one@example.com", "login")
        second = self.api(
            "POST", "/api/v1/auth/login-code",
            json_body={"email": "one@example.com", "code": c.body["devCode"]},
            headers={"X-Device-Id": "second"},
        )
        self.assertEqual(second.status, 200, second.body)
        c = self.request_code("one@example.com", "login")
        blocked = self.api(
            "POST", "/api/v1/auth/login-code",
            json_body={"email": "one@example.com", "code": c.body["devCode"]},
            headers={"X-Device-Id": "third"},
        )
        self.assert_error(blocked, 403, "device_limit")
        removed = self.api("DELETE", "/api/v1/account/devices", json_body={"deviceId": "second"}, token=token)
        self.assertEqual(removed.status, 200, removed.body)
        self.assertEqual(self.api("GET", "/api/v1/auth/me", token=second.body["token"]).status, 401)
        c2 = self.request_code("one@example.com", "login")
        ok = self.api(
            "POST", "/api/v1/auth/login-code",
            json_body={"email": "one@example.com", "code": c2.body["devCode"]},
            headers={"X-Device-Id": "third"},
        )
        self.assertEqual(ok.status, 200, ok.body)


# ---------------------------------------------------------------------------
# Portrait
# ---------------------------------------------------------------------------


class PortraitTests(ServerTestCase):
    def test_portrait_roundtrip_and_allowlist(self) -> None:
        self.assert_error(self.api("GET", "/api/v1/account/portrait"), 401, "unauthorized")
        token, _ = self.login_ok("portrait@example.com")
        initial = self.api("GET", "/api/v1/account/portrait", token=token)
        self.assertEqual(initial.status, 200)
        self.assertEqual(initial.body["portrait"], {})

        saved = self.api(
            "POST", "/api/v1/account/portrait",
            json_body={
                "genres": ["悬疑", "历史", "悬疑"],
                "themes": ["成长"],
                "moods": ["安静"],
                "listenTimes": ["睡前"],
                "occupation": "学生",
                "feedback": "喜欢温柔声线",
                "aiVoicePref": "云深",
                "allowRecommendations": True,
                "allowAnonymousAnalytics": False,
                "bookText": "should be dropped",
            },
            token=token,
        )
        self.assertEqual(saved.status, 200, saved.body)
        p = saved.body["portrait"]
        self.assertEqual(p["genres"], ["悬疑", "历史"])
        self.assertEqual(p["occupation"], "学生")
        self.assertIs(p["allowRecommendations"], True)
        self.assertNotIn("bookText", p)
        got = self.api("GET", "/api/v1/account/portrait", token=token)
        self.assertEqual(got.body["portrait"], p)

    def test_portrait_validation(self) -> None:
        token, _ = self.login_ok("badportrait@example.com")
        self.assert_error(
            self.api("POST", "/api/v1/account/portrait", json_body={"genres": "悬疑"}, token=token),
            400, "invalid_portrait",
        )
        self.assert_error(
            self.api("POST", "/api/v1/account/portrait", json_body={"occupation": "x" * 201}, token=token),
            400, "invalid_portrait",
        )
        self.assert_error(
            self.api("POST", "/api/v1/account/portrait", json_body={"allowRecommendations": "yes"}, token=token),
            400, "invalid_portrait",
        )
        cleaned = validate_portrait({"genres": [f"tag{i}" for i in range(40)]})
        self.assertEqual(len(cleaned["genres"]), 16)


# ---------------------------------------------------------------------------
# Payment / PRO
# ---------------------------------------------------------------------------


class PaymentTests(ServerTestCase):
    def test_plans_and_mock_payment_grants_pro(self) -> None:
        self.start_server(pay_mock=True)
        token, user = self.login_ok("buyer@example.com")
        self.assertIs(user["proActive"], False)
        plans = self.api("GET", "/api/v1/pay/plans")
        self.assertEqual(plans.status, 200)
        self.assertIs(plans.body["payConfigured"], True)
        self.assertIs(plans.body["wechatPay"], False)
        by_id = {p["id"]: p for p in plans.body["plans"]}
        self.assertEqual(by_id["month"]["amountFen"], 660)
        self.assertEqual(by_id["month"]["days"], 30)
        self.assertEqual(by_id["year"]["amountFen"], 6000)
        self.assertEqual(by_id["year"]["days"], 365)

        self.assert_error(
            self.api("POST", "/api/v1/pay/orders", json_body={"plan": "lifetime", "amountFen": 1}, token=token),
            400, "invalid_plan",
        )
        created = self.api("POST", "/api/v1/pay/orders", json_body={"plan": "month", "amountFen": 1}, token=token)
        self.assertEqual(created.status, 201, created.body)
        order = created.body["order"]
        self.assertEqual(order["plan"], "month")
        self.assertEqual(order["amountFen"], 660)  # server authoritative
        self.assertIs(order["mock"], True)
        self.assertEqual(order["status"], "pending")
        self.assertTrue(order["payUrl"].startswith("https://nomi-reader.duckdns.org/pay/"))
        order_id = order["orderId"]

        # Other users cannot read or pay this order.
        other_token, _ = self.login_ok("other@example.com")
        self.assert_error(self.api("GET", f"/api/v1/pay/orders/{order_id}", token=other_token), 404, "order_not_found")
        self.assert_error(self.api("POST", f"/api/v1/pay/mock/{order_id}", token=other_token), 404, "order_not_found")

        pending = self.api("GET", f"/api/v1/pay/orders/{order_id}", token=token)
        self.assertEqual(pending.body["order"]["status"], "pending")

        paid = self.api("POST", f"/api/v1/pay/mock/{order_id}", token=token)
        self.assertEqual(paid.status, 200, paid.body)
        self.assertEqual(paid.body["order"]["status"], "paid")
        self.assertIs(paid.body["order"]["proActive"], True)
        self.assertEqual(paid.body["order"]["proPlan"], "month")

        # Idempotent second call does not grant again.
        paid2 = self.api("POST", f"/api/v1/pay/mock/{order_id}", token=token)
        self.assertEqual(paid2.status, 200, paid2.body)
        me = self.api("GET", "/api/v1/auth/me", token=token).body["user"]
        self.assertIs(me["proActive"], True)
        self.assertEqual(me["proPlan"], "month")
        self.assertEqual(me["proSource"], "wechat")
        self.assertEqual(paid2.body["order"]["proUntil"], me["proUntil"])
        now = int(self.server.now_ms())
        self.assertAlmostEqual(me["proUntil"], now + 30 * 86_400_000, delta=5000)

        # Buying a year extends from the existing expiry.
        year = self.api("POST", "/api/v1/pay/orders", json_body={"plan": "year"}, token=token).body["order"]
        paid_year = self.api("POST", f"/api/v1/pay/mock/{year['orderId']}", token=token).body["order"]
        self.assertAlmostEqual(
            paid_year["proUntil"], now + (30 + 365) * 86_400_000, delta=5000
        )
        orders = self.api("GET", "/api/v1/pay/orders", token=token)
        self.assertEqual(len(orders.body["orders"]), 2)

    def test_auth_me_reads_current_pro_status(self) -> None:
        clock = FakeClock()
        self.start_server(clock=clock, pay_mock=True, token_days=90)
        token, user = self.login_ok("current-pro@example.com")
        self.assertIs(user["proActive"], False)
        order = self.api(
            "POST", "/api/v1/pay/orders", json_body={"plan": "month"}, token=token
        ).body["order"]
        paid = self.api("POST", f"/api/v1/pay/mock/{order['orderId']}", token=token)
        self.assertEqual(paid.status, 200, paid.body)
        until = int(paid.body["order"]["proUntil"])

        me = self.api("GET", "/api/v1/auth/me", token=token).body["user"]
        self.assertIs(me["proActive"], True)
        self.assertEqual(me["proUntil"], until)
        self.assertEqual(me["proPlan"], "month")
        self.assertEqual(me["proSource"], "wechat")

        # Server computes proActive against the current server clock on every read:
        # once PRO expires the same still-valid session immediately reads as not PRO.
        clock.advance(until - clock.now + 1)
        expired = self.api("GET", "/api/v1/auth/me", token=token).body["user"]
        self.assertIs(expired["proActive"], False)
        self.assertEqual(expired["proUntil"], until)
        self.assertEqual(expired["proPlan"], "")
        self.assertEqual(expired["proSource"], "")

    def test_mock_payment_unavailable_without_flag(self) -> None:
        token, _ = self.login_ok("nopay@example.com")
        self.assert_error(
            self.api("POST", "/api/v1/pay/orders", json_body={"plan": "month"}, token=token),
            503, "pay_not_configured",
        )
        self.assert_error(
            self.api("POST", "/api/v1/pay/mock/anything", token=token), 404, "not_found"
        )

    def test_pay_page_handles_unknown_expired_and_paid_orders(self) -> None:
        clock = FakeClock()
        self.start_server(clock=clock, pay_mock=True)
        token, _ = self.login_ok("page@example.com")
        unknown = self.api("GET", "/pay/DOESNOTEXIST")
        self.assertEqual(unknown.status, 404)
        self.assertIn("text/html", unknown.headers.get("content-type", ""))

        order = self.api("POST", "/api/v1/pay/orders", json_body={"plan": "month"}, token=token).body["order"]
        pending_page = self.api("GET", f"/pay/{order['orderId']}")
        self.assertEqual(pending_page.status, 404)  # mock orders have no real pay URL
        self.assertEqual(pending_page.headers["cache-control"], "no-store")

        self.api("POST", f"/api/v1/pay/mock/{order['orderId']}", token=token)
        paid_page = self.api("GET", f"/pay/{order['orderId']}")
        self.assertEqual(paid_page.status, 200)
        self.assertIn("支付成功", paid_page.raw.decode("utf-8"))

        order2 = self.api("POST", "/api/v1/pay/orders", json_body={"plan": "month"}, token=token).body["order"]
        clock.advance(31 * 60 * 1000)
        expired_page = self.api("GET", f"/pay/{order2['orderId']}")
        self.assertEqual(expired_page.status, 410)
        fetched = self.api("GET", f"/api/v1/pay/orders/{order2['orderId']}", token=token)
        self.assertEqual(fetched.body["order"]["status"], "closed")
        closed_pay = self.api("POST", f"/api/v1/pay/mock/{order2['orderId']}", token=token)
        self.assertEqual(closed_pay.status, 200)
        self.assertEqual(closed_pay.body["order"]["status"], "closed")

    def test_apply_payment_success_checks_amount_and_txn_uniqueness(self) -> None:
        self.start_server(pay_mock=True)
        token, _ = self.login_ok("strict@example.com")
        o1 = self.api("POST", "/api/v1/pay/orders", json_body={"plan": "month"}, token=token).body["order"]
        import types

        dummy = types.SimpleNamespace(server=self.server)
        apply = nomi_server.NomiRequestHandler._apply_payment_success
        with self.assertRaises(nomi_server.ApiError) as ctx:
            apply(dummy, o1["orderId"], "TXN-1", 1)
        self.assertEqual(ctx.exception.code, "pay_amount_mismatch")
        apply(dummy, o1["orderId"], "TXN-1", 660)
        apply(dummy, o1["orderId"], "TXN-1", 660)  # idempotent
        o2 = self.api("POST", "/api/v1/pay/orders", json_body={"plan": "month"}, token=token).body["order"]
        with self.assertRaises(nomi_server.ApiError) as ctx:
            apply(dummy, o2["orderId"], "TXN-1", 660)
        self.assertEqual(ctx.exception.code, "duplicate_transaction")

    def test_wechat_notify_requires_provider(self) -> None:
        response = self.api("POST", "/api/v1/pay/wechat/notify", raw_body=b"{}")
        self.assertEqual(response.status, 503)
        self.assertEqual(response.body["code"], "FAIL")


# ---------------------------------------------------------------------------
# Admin + redeem codes
# ---------------------------------------------------------------------------


class SyncProTests(ServerTestCase):
    """Cloud sync is a PRO entitlement enforced by the server on every request."""

    ADMIN = "test-admin-token-sync"

    def setUp(self) -> None:
        super().setUp()
        self.clock = FakeClock()
        self.start_server(clock=self.clock, pay_mock=True, admin_token=self.ADMIN)

    def admin(self, method: str, path: str, **kwargs: Any) -> ApiResponse:
        headers = dict(kwargs.pop("headers", None) or {})
        headers["X-Admin-Token"] = self.ADMIN
        return self.api(method, "/api/v1/admin" + path, headers=headers, **kwargs)

    def test_sync_requires_pro_confirmed_by_server(self) -> None:
        self.assert_error(self.api("GET", "/api/v1/sync"), 401, "unauthorized")
        self.assert_error(
            self.api("PUT", "/api/v1/sync", json_body={"version": 1}),
            401, "unauthorized",
        )
        token, user = self.login_ok("sync-pro@example.com")
        payload = {"version": 1, "prefs": {"read_theme": "dark"}, "books": {"b1": {"page": 3}}}

        # A valid login without PRO cannot read or write cloud sync, even by calling the API directly.
        self.assert_error(
            self.api("GET", "/api/v1/sync", token=token),
            403, "pro_required", "该功能为 NOMI PRO 权益，请先开通或兑换会员",
        )
        self.assert_error(
            self.api("PUT", "/api/v1/sync", json_body=payload, token=token),
            403, "pro_required", "该功能为 NOMI PRO 权益，请先开通或兑换会员",
        )

        # Redeeming a code makes the server accept sync immediately (no client-side grant).
        created = self.admin(
            "POST", "/redeem-codes",
            json_body={
                "days": 7, "count": 1, "maxUses": 1,
                "expiresAt": self.clock.now + 86_400_000, "note": "sync test",
            },
        )
        self.assertEqual(created.status, 201, created.body)
        redeemed = self.api(
            "POST", "/api/v1/pay/redeem",
            json_body={"code": created.body["codes"][0]}, token=token,
        )
        self.assertEqual(redeemed.status, 200, redeemed.body)
        self.assertIs(redeemed.body["user"]["proActive"], True)
        until = int(redeemed.body["user"]["proUntil"])

        put = self.api("PUT", "/api/v1/sync", json_body=payload, token=token)
        self.assertEqual(put.status, 200, put.body)
        got = self.api("GET", "/api/v1/sync", token=token)
        self.assertEqual(got.status, 200, got.body)
        self.assertEqual(got.body["data"], payload)

        # Boundary: one millisecond before expiry is still PRO; at pro_until the server rejects.
        self.clock.now = until - 1
        self.assertEqual(self.api("GET", "/api/v1/sync", token=token).status, 200)
        self.clock.now = until
        self.assert_error(
            self.api("GET", "/api/v1/sync", token=token),
            403, "pro_required", "该功能为 NOMI PRO 权益，请先开通或兑换会员",
        )
        self.assert_error(
            self.api("PUT", "/api/v1/sync", json_body=payload, token=token),
            403, "pro_required", "该功能为 NOMI PRO 权益，请先开通或兑换会员",
        )

        # Admin grant restores access; admin revoke removes it immediately.
        self.clock.advance(1_000)
        granted = self.admin(
            "POST", f"/users/{user['id']}/pro",
            json_body={"action": "grant", "days": 1, "note": "补偿"},
        )
        self.assertEqual(granted.status, 200, granted.body)
        self.assertIs(granted.body["user"]["proActive"], True)
        self.assertEqual(self.api("GET", "/api/v1/sync", token=token).status, 200)
        self.assertEqual(
            self.api("PUT", "/api/v1/sync", json_body=payload, token=token).status, 200
        )

        revoked = self.admin(
            "POST", f"/users/{user['id']}/pro", json_body={"action": "revoke"}
        )
        self.assertEqual(revoked.status, 200, revoked.body)
        self.assertIs(revoked.body["user"]["proActive"], False)
        self.assert_error(
            self.api("GET", "/api/v1/sync", token=token),
            403, "pro_required", "该功能为 NOMI PRO 权益，请先开通或兑换会员",
        )
        self.assert_error(
            self.api("PUT", "/api/v1/sync", json_body=payload, token=token),
            403, "pro_required", "该功能为 NOMI PRO 权益，请先开通或兑换会员",
        )


class SponsorPausedTests(ServerTestCase):
    """Personal-QR sponsorship is off by default to avoid account / compliance risk."""

    def test_sponsor_qr_paused_by_default(self) -> None:
        info = self.api("GET", "/api/v1/pay/sponsor")
        self.assertEqual(info.status, 200, info.body)
        self.assertIs(info.body["enabled"], False)
        self.assertEqual(info.body["qrUrl"], "")
        self.assertIs(info.body["manualReview"], False)
        self.assertIn("暂停", info.body["reviewHint"])
        qr = self.api("GET", "/sponsor-qr.jpg")
        self.assertEqual(qr.status, 404)
        self.assertEqual(qr.body["code"], "sponsor_disabled")

        token, _ = self.login_ok("paused@example.com")
        self.assert_error(
            self.api("POST", "/api/v1/pay/orders", json_body={"plan": "month"}, token=token),
            503, "pay_not_configured",
        )
        # Creating or submitting a manual claim is refused while paused.
        self.assert_error(
            self.api("POST", "/api/v1/pay/sponsor-claims", json_body={"plan": "month"}, token=token),
            403, "sponsor_disabled",
        )
        self.assert_error(
            self.api("POST", "/api/v1/pay/sponsor-claims/SFAKE/submit", json_body={}, token=token),
            403, "sponsor_disabled",
        )
        # Listing existing claims and admin review stay available for legacy records.
        listed = self.api("GET", "/api/v1/pay/sponsor-claims", token=token)
        self.assertEqual(listed.status, 200, listed.body)
        self.assertEqual(listed.body["claims"], [])
        page = self.api("GET", "/").raw.decode("utf-8")
        self.assertIn("个人收款码赞助已经暂停", page)

    def test_enabled_flag_without_qr_file_still_unavailable(self) -> None:
        # The repo no longer ships a real collection QR; even with the flag on,
        # nothing is served unless an operator explicitly places a file.
        self.start_server(sponsor_qr_enabled=True)
        info = self.api("GET", "/api/v1/pay/sponsor")
        self.assertEqual(info.status, 200, info.body)
        self.assertIs(info.body["enabled"], False)
        self.assertEqual(info.body["qrUrl"], "")
        qr = self.api("GET", "/sponsor-qr.jpg")
        self.assertEqual(qr.status, 404)
        self.assertEqual(qr.body["code"], "not_found")


class SponsorClaimTests(ServerTestCase):
    ADMIN = "test-admin-token-456"

    def setUp(self) -> None:
        super().setUp()
        # Flow tests opt in explicitly and point the server at a throwaway test
        # image; the real repo no longer contains a personal collection QR.
        original_path = nomi_server.SPONSOR_QR_PATH
        tmp_qr = Path(self._tmp.name) / "sponsor_test.jpg"
        tmp_qr.write_bytes(b"\xff\xd8\xff\xd9")
        nomi_server.SPONSOR_QR_PATH = tmp_qr
        self.addCleanup(setattr, nomi_server, "SPONSOR_QR_PATH", original_path)
        self.start_server(pay_mock=False, admin_token=self.ADMIN, sponsor_qr_enabled=True)

    def admin(self, method: str, path: str, **kwargs: Any) -> ApiResponse:
        headers = dict(kwargs.pop("headers", None) or {})
        headers["X-Admin-Token"] = self.ADMIN
        return self.api(method, "/api/v1/admin" + path, headers=headers, **kwargs)

    def test_sponsor_qr_info_and_manual_claim_flow(self) -> None:
        info = self.api("GET", "/api/v1/pay/sponsor")
        self.assertEqual(info.status, 200, info.body)
        self.assertIs(info.body["enabled"], True)
        self.assertIs(info.body["manualReview"], True)
        self.assertTrue(info.body["qrUrl"].endswith("/sponsor-qr.jpg"))
        self.assertEqual({p["id"]: p["amountFen"] for p in info.body["plans"]}, {"month": 660, "year": 6000})
        qr = self.api("GET", "/sponsor-qr.jpg")
        self.assertEqual(qr.status, 200)
        self.assertTrue(qr.raw.startswith(b"\xff\xd8"))  # JPEG bytes

        self.assert_error(
            self.api("POST", "/api/v1/pay/sponsor-claims", json_body={"plan": "year"}),
            401, "unauthorized",
        )
        token, user = self.login_ok("sponsor@example.com", nickname="赞助者")
        self.assert_error(
            self.api("POST", "/api/v1/pay/sponsor-claims", json_body={"plan": "lifetime"}, token=token),
            400, "invalid_plan",
        )
        created = self.api("POST", "/api/v1/pay/sponsor-claims", json_body={"plan": "year", "amountFen": 1}, token=token)
        self.assertEqual(created.status, 201, created.body)
        claim = created.body["claim"]
        self.assertEqual(claim["claimId"][0], "S")
        self.assertEqual(claim["plan"], "year")
        self.assertEqual(claim["amountFen"], 6000)  # server-authoritative, client cannot choose amount
        self.assertEqual(claim["days"], 365)
        self.assertRegex(claim["remarkCode"], r"^NM[A-Z0-9]{6}$")
        self.assertEqual(claim["status"], "created")
        self.assertIs(created.body["existing"], False)

        # Re-opening the sheet reuses the active claim instead of issuing endless remark codes.
        again = self.api("POST", "/api/v1/pay/sponsor-claims", json_body={"plan": "month"}, token=token)
        self.assertEqual(again.status, 200, again.body)
        self.assertIs(again.body["existing"], True)
        self.assertEqual(again.body["claim"]["claimId"], claim["claimId"])

        # Created claims are not shown as pending for review until the user says "I have paid".
        self.assertEqual(self.admin("GET", "/sponsor-claims?status=pending").body["total"], 0)
        other_token, _ = self.login_ok("not-owner@example.com")
        self.assert_error(
            self.api("POST", f"/api/v1/pay/sponsor-claims/{claim['claimId']}/submit", json_body={}, token=other_token),
            404, "claim_not_found",
        )
        submitted = self.api(
            "POST", f"/api/v1/pay/sponsor-claims/{claim['claimId']}/submit",
            json_body={"payerName": "微信昵称尾字*圆", "userNote": "付了 60"}, token=token,
        )
        self.assertEqual(submitted.status, 200, submitted.body)
        self.assertEqual(submitted.body["claim"]["status"], "pending")
        self.assertEqual(submitted.body["claim"]["payerName"], "微信昵称尾字*圆")

        pending = self.admin("GET", "/sponsor-claims?status=pending&q=sponsor%40example.com")
        self.assertEqual(pending.status, 200, pending.body)
        self.assertEqual(pending.body["total"], 1)
        row = pending.body["claims"][0]
        self.assertEqual(row["claimId"], claim["claimId"])
        self.assertEqual(row["email"], "sponsor@example.com")
        self.assertEqual(row["nickname"], "赞助者")
        self.assertEqual(row["remarkCode"], claim["remarkCode"])
        self.assertEqual(row["userNote"], "付了 60")
        stats = self.admin("GET", "/stats").body["stats"]
        self.assertEqual(stats["pendingSponsorClaims"], 1)

        approved = self.admin(
            "POST", f"/sponsor-claims/{claim['claimId']}/approve", json_body={"note": "收款备注已核对"},
        )
        self.assertEqual(approved.status, 200, approved.body)
        self.assertEqual(approved.body["claim"]["status"], "approved")
        self.assertEqual(approved.body["claim"]["adminNote"], "收款备注已核对")
        self.assertIs(approved.body["user"]["proActive"], True)
        until = approved.body["user"]["proUntil"]
        now = self.server.now_ms()
        self.assertAlmostEqual(until, now + 365 * 86_400_000, delta=5000)

        # Idempotent replay: no double grant.
        approved2 = self.admin("POST", f"/sponsor-claims/{claim['claimId']}/approve", json_body={})
        self.assertEqual(approved2.status, 200, approved2.body)
        self.assertEqual(approved2.body["user"]["proUntil"], until)

        me = self.api("GET", "/api/v1/auth/me", token=token).body["user"]
        self.assertIs(me["proActive"], True)
        self.assertEqual(me["proPlan"], "year")
        self.assertEqual(me["proSource"], "sponsor_qr")
        self.assertEqual(me["proUntil"], until)
        claims = self.api("GET", "/api/v1/pay/sponsor-claims", token=token)
        self.assertEqual(claims.status, 200)
        self.assertEqual(claims.body["claims"][0]["status"], "approved")
        grants = self.admin("GET", f"/users/{user['id']}").body["user"]["proGrants"]
        self.assertEqual(len(grants), 1)
        self.assertEqual(grants[0]["source"], "sponsor_qr")
        self.assertEqual(grants[0]["orderId"], claim["claimId"])
        self.assertEqual(self.admin("GET", "/sponsor-claims?status=pending").body["total"], 0)

    def test_sponsor_reject_and_cancel(self) -> None:
        token, _ = self.login_ok("reject@example.com")
        claim = self.api("POST", "/api/v1/pay/sponsor-claims", json_body={"plan": "month"}, token=token).body["claim"]
        self.api("POST", f"/api/v1/pay/sponsor-claims/{claim['claimId']}/submit", json_body={}, token=token)
        rejected = self.admin(
            "POST", f"/sponsor-claims/{claim['claimId']}/reject", json_body={"note": "备注对不上"},
        )
        self.assertEqual(rejected.status, 200, rejected.body)
        self.assertEqual(rejected.body["claim"]["status"], "rejected")
        self.assertIs(rejected.body["user"]["proActive"], False)
        again = self.admin("POST", f"/sponsor-claims/{claim['claimId']}/reject", json_body={})
        self.assertEqual(again.status, 200)
        self.assert_error(
            self.admin("POST", f"/sponsor-claims/{claim['claimId']}/approve", json_body={}),
            409, "claim_not_pending",
        )
        self.assertEqual(self.api("GET", "/api/v1/auth/me", token=token).body["user"]["proActive"], False)
        my_claims = self.api("GET", "/api/v1/pay/sponsor-claims", token=token).body["claims"]
        self.assertEqual(my_claims[0]["status"], "rejected")
        self.assertEqual(my_claims[0]["adminNote"], "备注对不上")
        # A rejected claim is terminal: it cannot be canceled or approved afterwards.
        self.assert_error(
            self.api("POST", f"/api/v1/pay/sponsor-claims/{claim['claimId']}/cancel", token=token),
            409, "claim_closed",
        )

        # A user can cancel an unsubmitted claim and then start a fresh one with another plan.
        first = self.api("POST", "/api/v1/pay/sponsor-claims", json_body={"plan": "year"}, token=token).body["claim"]
        canceled = self.api("POST", f"/api/v1/pay/sponsor-claims/{first['claimId']}/cancel", token=token)
        self.assertEqual(canceled.status, 200, canceled.body)
        self.assertEqual(canceled.body["claim"]["status"], "canceled")
        fresh = self.api("POST", "/api/v1/pay/sponsor-claims", json_body={"plan": "month"}, token=token)
        self.assertEqual(fresh.status, 201, fresh.body)
        self.assertEqual(fresh.body["claim"]["plan"], "month")
        self.assertNotEqual(fresh.body["claim"]["remarkCode"], first["remarkCode"])
        self.assert_error(
            self.api("POST", f"/api/v1/pay/sponsor-claims/{first['claimId']}/submit", json_body={}, token=token),
            409, "claim_closed",
        )
        # Need admin auth for review endpoints.
        self.assertEqual(self.api("GET", "/api/v1/admin/sponsor-claims").status, 401)

    def test_sponsor_copy_and_pages(self) -> None:
        """v5 官网首页（index.html）与三栏帮助文档（docs.html）的文案、互链与 CSP 哈希。"""
        landing = self.api("GET", "/")
        self.assertEqual(landing.status, 200)
        self.assertIn("text/html", landing.headers.get("content-type", ""))
        csp = landing.headers.get("content-security-policy", "")
        self.assertIn("default-src 'none'", csp)
        self.assertIn("script-src 'sha256-", csp)
        html = landing.raw.decode("utf-8")
        self.assertIn('id="scenes"', html)
        self.assertIn('href="docs.html"', html)
        self.assertNotIn("帮助文档与常见问题", html)
        for text in ("诺眠 NOMI", "本地优先", "Kokoro v1.1", "翻译听", "AI 哄睡对话",
                     "三路混音", "平衡音量", "Jamendo", "LRCLIB", "帮助文档", "下载 APK"):
            self.assertIn(text, html)
        for retired in ("iTunes 试听", "免费试听片段", "约 30 秒"):
            self.assertNotIn(retired, html)
        self.assertNotIn("卖惨", html)
        # Home inline script hash must match CSP byte-for-byte.
        m = re.search(r"<script>(.*?)</script>", html, re.S)
        self.assertIsNotNone(m)
        digest = base64.b64encode(hashlib.sha256(m.group(1).encode("utf-8")).digest()).decode("ascii")
        self.assertIn("script-src 'sha256-%s'" % digest, csp)
        # Index page uses the real PNG logo (data URI), not the old stretched /icon.png cover.
        self.assertNotIn('<div class="cover"><img', html)

        for docs_path in ("/docs.html", "/docs/", "/docs/index.html"):
            docs = self.api("GET", docs_path)
            self.assertEqual(docs.status, 200, docs_path)
            self.assertIn("text/html", docs.headers.get("content-type", ""))
            dcsp = docs.headers.get("content-security-policy", "")
            self.assertIn("default-src 'none'", dcsp)
            self.assertIn("script-src 'sha256-", dcsp)
            dhtml = docs.raw.decode("utf-8")
            self.assertIn('href="index.html"', dhtml)
            self.assertIn("返回官网", dhtml)
            self.assertIn("本页目录", dhtml)
            for text in ("帮助文档", "诺眠 NOMI", "系统 TTS", "翻译听", "AI 模型"):
                self.assertIn(text, dhtml)
            dm = re.search(r"<script>(.*?)</script>", dhtml, re.S)
            self.assertIsNotNone(dm)
            ddigest = base64.b64encode(hashlib.sha256(dm.group(1).encode("utf-8")).digest()).decode("ascii")
            self.assertIn("script-src 'sha256-%s'" % ddigest, dcsp)

        admin = self.api("GET", "/admin").raw.decode("utf-8")
        self.assertIn("个人收款码赞助", admin)

class AdminTests(ServerTestCase):
    ADMIN = "test-admin-token-123"

    def setUp(self) -> None:
        super().setUp()
        self.start_server(pay_mock=True, admin_token=self.ADMIN)

    def admin(self, method: str, path: str, **kwargs: Any) -> ApiResponse:
        headers = dict(kwargs.pop("headers", None) or {})
        headers["X-Admin-Token"] = self.ADMIN
        return self.api(method, "/api/v1/admin" + path, headers=headers, **kwargs)

    def future_ms(self, days: int = 30) -> int:
        return self.server.now_ms() + days * 86_400_000

    def test_admin_auth(self) -> None:
        self.assert_error(self.api("GET", "/api/v1/admin/stats"), 401, "admin_unauthorized")
        self.assert_error(
            self.api("GET", "/api/v1/admin/stats", headers={"X-Admin-Token": "wrong"}),
            401, "admin_unauthorized",
        )
        ok = self.admin("GET", "/stats")
        self.assertEqual(ok.status, 200)
        stats = ok.body["stats"]
        for key in (
            "users", "proUsers", "paidOrders", "revenueFen", "pendingOrders",
            "devices", "redeemCodes", "portraitUsers", "payConfigured",
        ):
            self.assertIn(key, stats)
        self.assertIs(stats["payConfigured"], True)
        self.assertIs(stats["wechatPay"], False)

    def test_admin_user_detail_and_pro_grant_revoke(self) -> None:
        token, user = self.login_ok("vip@example.com", headers={"X-Device-Id": "dev-1", "X-Device-Name": "Phone"})
        self.api("POST", "/api/v1/account/portrait", json_body={"genres": ["科幻"], "allowRecommendations": True}, token=token)
        order = self.api("POST", "/api/v1/pay/orders", json_body={"plan": "month"}, token=token).body["order"]
        self.api("POST", f"/api/v1/pay/mock/{order['orderId']}", token=token)

        detail = self.admin("GET", f"/users/{user['id']}")
        self.assertEqual(detail.status, 200, detail.body)
        u = detail.body["user"]
        self.assertIs(u["proActive"], True)
        self.assertEqual(u["proPlan"], "month")
        self.assertEqual(len(u["orders"]), 1)
        self.assertEqual(len(u["proGrants"]), 1)
        self.assertEqual(u["portrait"]["genres"], ["科幻"])
        self.assertEqual(len(u["devices"]), 1)
        self.assertEqual(u["devices"][0]["name"], "Phone")

        granted = self.admin(
            "POST", f"/users/{user['id']}/pro",
            json_body={"action": "grant", "days": 7, "note": "活动赠送"},
        )
        self.assertEqual(granted.status, 200, granted.body)
        self.assertAlmostEqual(
            granted.body["user"]["proUntil"], u["proUntil"] + 7 * 86_400_000, delta=5000
        )
        self.assert_error(
            self.admin("POST", f"/users/{user['id']}/pro", json_body={"action": "grant", "days": 0}),
            400, "invalid_days",
        )
        revoked = self.admin("POST", f"/users/{user['id']}/pro", json_body={"action": "revoke"})
        self.assertEqual(revoked.status, 200, revoked.body)
        self.assertIs(revoked.body["user"]["proActive"], False)
        me = self.api("GET", "/api/v1/auth/me", token=token).body["user"]
        self.assertIs(me["proActive"], False)

        removed = self.admin("DELETE", f"/users/{user['id']}/devices/dev-1")
        self.assertEqual(removed.status, 200)
        self.assertEqual(self.api("GET", "/api/v1/auth/me", token=token).status, 401)

    def test_redeem_code_lifecycle(self) -> None:
        token, user = self.login_ok("redeem@example.com")
        created = self.admin(
            "POST", "/redeem-codes",
            json_body={"days": 30, "count": 2, "maxUses": 1, "expiresAt": self.future_ms(), "note": "测试活动"},
        )
        self.assertEqual(created.status, 201, created.body)
        codes = created.body["codes"]
        self.assertEqual(len(codes), 2)
        self.assertRegex(codes[0], r"^[A-Z0-9]{4}-[A-Z0-9]{4}-[A-Z0-9]{4}-[A-Z0-9]{4}$")
        listed = self.admin("GET", "/redeem-codes")
        self.assertEqual(len(listed.body["codes"]), 2)
        self.assertNotIn(codes[0], listed.raw.decode("utf-8"))  # plaintext never stored/returned

        bad = self.api("POST", "/api/v1/pay/redeem", json_body={"code": "AAAA-BBBB-CCCC-DDDD"}, token=token)
        self.assert_error(bad, 404, "redeem_invalid")
        ok = self.api("POST", "/api/v1/pay/redeem", json_body={"code": codes[0].lower()}, token=token)
        self.assertEqual(ok.status, 200, ok.body)
        self.assertEqual(ok.body["days"], 30)
        self.assertIs(ok.body["user"]["proActive"], True)
        self.assertEqual(ok.body["user"]["proSource"], "redeem")
        again = self.api("POST", "/api/v1/pay/redeem", json_body={"code": codes[0]}, token=token)
        self.assert_error(again, 400, "redeem_exhausted")

        other_token, _ = self.login_ok("second@example.com")
        exhausted = self.api("POST", "/api/v1/pay/redeem", json_body={"code": codes[0]}, token=other_token)
        self.assert_error(exhausted, 400, "redeem_exhausted")

        # Disable / delete a freshly created single-use code
        fresh = self.admin(
            "POST", "/redeem-codes", json_body={"days": 7, "count": 1, "maxUses": 1, "expiresAt": self.future_ms(7)}
        )
        fresh_code = fresh.body["codes"][0]
        all_codes = self.admin("GET", "/redeem-codes").body["codes"]
        code_id = next(c["id"] for c in all_codes if c["days"] == 7)
        disabled = self.admin("POST", f"/redeem-codes/{code_id}/disable", json_body={"disabled": True})
        self.assertEqual(disabled.status, 200)
        self.assert_error(
            self.api("POST", "/api/v1/pay/redeem", json_body={"code": fresh_code}, token=other_token),
            404, "redeem_invalid",
        )
        deleted = self.admin("DELETE", f"/redeem-codes/{code_id}")
        self.assertEqual(deleted.status, 200)
        self.assertEqual(len(self.admin("GET", "/redeem-codes").body["codes"]), 2)

    def test_redeem_usage_visibility_and_filters(self) -> None:
        token1, user1 = self.login_ok("redeem1@example.com", nickname="一号")
        token2, user2 = self.login_ok("redeem2@example.com", nickname="二号")
        token3, user3 = self.login_ok("redeem3@example.com", nickname="三号")
        created = self.admin("POST", "/redeem-codes", json_body={"days": 30, "count": 3, "maxUses": 1, "expiresAt": self.future_ms(), "note": "活动A"})
        self.assertEqual(created.status, 201, created.body)
        codes = created.body["codes"]
        ids = created.body["ids"]
        self.assertEqual(len(ids), 3)
        self.assertEqual(len(set(ids)), 3)

        # user1 兑换第 1 个码
        redeem = self.api("POST", "/api/v1/pay/redeem", json_body={"code": codes[0].lower()}, token=token1)
        self.assertEqual(redeem.status, 200, redeem.body)
        pro_until = redeem.body["proUntil"]
        self.assertIs(redeem.body["user"]["proActive"], True)

        # 管理员用户列表：PRO 筛选 + 汇总 + 剩余天数
        active = self.admin("GET", "/users?pro=active")
        self.assertEqual(active.status, 200, active.body)
        self.assertEqual(active.body["total"], 1)
        u = active.body["users"][0]
        self.assertEqual(u["id"], user1["id"])
        self.assertIs(u["proActive"], True)
        self.assertEqual(u["proRemainingDays"], 30)
        self.assertEqual(u["proUntil"], pro_until)
        self.assertIs(u["proExpired"], False)
        ps = active.body["proSummary"]
        self.assertEqual((ps["total"], ps["active"], ps["expiring7d"], ps["expired"], ps["never"]), (3, 1, 0, 0, 2))
        self.assertEqual(self.admin("GET", "/users?pro=never").body["total"], 2)
        self.assertEqual(self.admin("GET", "/users?pro=expired").body["total"], 0)
        self.assertEqual(self.admin("GET", "/users?pro=expiring").body["total"], 0)

        # 用户详情包含兑换记录
        detail = self.admin("GET", f"/users/{user1['id']}")
        self.assertEqual(detail.status, 200, detail.body)
        rr = detail.body["user"]["redeemRedemptions"]
        self.assertEqual(len(rr), 1)
        self.assertEqual(rr[0]["codeId"], ids[0])
        self.assertEqual(rr[0]["days"], 30)
        self.assertEqual(rr[0]["hint"], codes[0][-4:])
        self.assertEqual(rr[0]["proUntilAfter"], pro_until)

        # 兑换码列表返回状态、使用人与明细
        listed = self.admin("GET", "/redeem-codes")
        self.assertEqual(listed.status, 200, listed.body)
        self.assertEqual(listed.body["redemptionsTotal"], 1)
        self.assertEqual(len(listed.body["redemptions"]), 1)
        red = listed.body["redemptions"][0]
        self.assertEqual(red["email"], "redeem1@example.com")
        self.assertEqual(red["nickname"], "一号")
        self.assertEqual(red["days"], 30)
        self.assertEqual(red["proUntilAfter"], pro_until)
        self.assertIs(red["userProActive"], True)
        by_id = {c["id"]: c for c in listed.body["codes"]}
        used = by_id[ids[0]]
        self.assertEqual(used["status"], "used")
        self.assertEqual(used["usedCount"], 1)
        self.assertEqual(used["remainingUses"], 0)
        self.assertEqual(len(used["redemptions"]), 1)
        self.assertEqual(used["redemptions"][0]["email"], "redeem1@example.com")
        self.assertGreater(used["lastUsedAt"], 0)
        self.assertEqual(by_id[ids[1]]["status"], "available")
        self.assertEqual(by_id[ids[1]]["remainingUses"], 1)
        self.assertEqual(listed.body["summary"]["used"], 1)
        self.assertEqual(listed.body["summary"]["available"], 2)
        self.assertEqual(listed.body["summary"]["redemptions"], 1)

        # 兑换码筛选：状态、使用人邮箱 / 尾号
        self.assertEqual(len(self.admin("GET", "/redeem-codes?status=used").body["codes"]), 1)
        self.assertEqual(len(self.admin("GET", "/redeem-codes?status=available").body["codes"]), 2)
        by_user = self.admin("GET", "/redeem-codes?q=redeem1%40example.com")
        self.assertEqual([c["id"] for c in by_user.body["codes"]], [ids[0]])
        by_hint = self.admin("GET", f"/redeem-codes?q={codes[1][-4:]}")
        self.assertEqual([c["id"] for c in by_hint.body["codes"]], [ids[1]])

        # 统计含兑换人数与已过期人数
        stats = self.admin("GET", "/stats").body["stats"]
        self.assertEqual(stats["redeemUsers"], 1)
        self.assertEqual(stats["redeemRedemptions"], 1)
        self.assertEqual(stats["proExpired"], 0)

        # 多使用次数码：两人兑换后记录两位使用人
        multi = self.admin("POST", "/redeem-codes", json_body={"days": 7, "count": 1, "maxUses": 2, "expiresAt": self.future_ms(7), "note": "双人码"})
        multi_code = multi.body["codes"][0]
        multi_id = multi.body["ids"][0]
        self.assertEqual(self.api("POST", "/api/v1/pay/redeem", json_body={"code": multi_code}, token=token2).status, 200)
        self.assertEqual(self.api("POST", "/api/v1/pay/redeem", json_body={"code": multi_code}, token=token3).status, 200)
        listed2 = self.admin("GET", "/redeem-codes?status=used")
        multi_row = next(c for c in listed2.body["codes"] if c["id"] == multi_id)
        self.assertEqual(multi_row["usedCount"], 2)
        self.assertEqual(len(multi_row["redemptions"]), 2)
        self.assertEqual({x["email"] for x in multi_row["redemptions"]}, {"redeem2@example.com", "redeem3@example.com"})

        # 删除用户时同步回退兑换码已用次数
        self.assertEqual(self.admin("DELETE", f"/users/{user3['id']}").status, 200)
        partial = self.admin("GET", "/redeem-codes?status=partial")
        row = next(c for c in partial.body["codes"] if c["id"] == multi_id)
        self.assertEqual(row["usedCount"], 1)
        self.assertEqual(row["remainingUses"], 1)
        self.assertEqual(len(row["redemptions"]), 1)

        # 过期用户筛选
        with self.server.db.transaction() as conn:
            conn.execute(
                "UPDATE users SET pro_until = ?, pro_plan = 'redeem', pro_source = 'redeem' WHERE id = ?",
                (self.server.now_ms() - 86_400_000, user2["id"]),
            )
        expired = self.admin("GET", "/users?pro=expired")
        self.assertEqual(expired.body["total"], 1)
        eu = expired.body["users"][0]
        self.assertIs(eu["proActive"], False)
        self.assertIs(eu["proExpired"], True)
        self.assertEqual(eu["proRemainingDays"], 0)
        self.assertEqual(eu["proPlan"], "")
        self.assertEqual(self.admin("GET", "/stats").body["stats"]["proExpired"], 1)

    def test_redeem_code_expired_status_filter(self) -> None:
        created = self.admin(
            "POST", "/redeem-codes",
            json_body={"days": 5, "count": 1, "maxUses": 1, "expiresAt": self.future_ms(5)},
        )
        self.assertEqual(created.status, 201, created.body)
        code = created.body["codes"][0]
        cid = created.body["ids"][0]
        # 模拟兑换码后来到期：直接把数据库中的 expires_at 改为过去
        with self.server.db.transaction() as conn:
            conn.execute(
                "UPDATE redeem_codes SET expires_at = ? WHERE id = ?",
                (self.server.now_ms() - 1000, cid),
            )
        expired = self.admin("GET", "/redeem-codes?status=expired")
        self.assertEqual([c["id"] for c in expired.body["codes"]], [cid])
        self.assertEqual(expired.body["codes"][0]["status"], "expired")
        self.assertEqual(expired.body["summary"]["expired"], 1)
        token, _ = self.login_ok("expired-code@example.com")
        bad = self.api("POST", "/api/v1/pay/redeem", json_body={"code": code}, token=token)
        self.assert_error(bad, 400, "redeem_expired")

    def test_redeem_code_requires_finite_expiry(self) -> None:
        base = {"days": 30, "count": 1, "maxUses": 1}
        for bad_expiry in (
            None,          # 未提供 expiresAt
            0,             # 旧的「0 = 永久」写法
            self.server.now_ms() - 1000,  # 已过去
            True,          # 布尔值不是合法时间戳
            "9999999999999",
        ):
            body = dict(base)
            if bad_expiry is not None:
                body["expiresAt"] = bad_expiry
            res = self.admin("POST", "/redeem-codes", json_body=body)
            self.assert_error(res, 400, "invalid_expires")
        self.assertEqual(self.admin("GET", "/redeem-codes").body["codes"], [])

        expires = self.future_ms(10)
        ok = self.admin("POST", "/redeem-codes", json_body={**base, "expiresAt": expires})
        self.assertEqual(ok.status, 201, ok.body)
        self.assertEqual(ok.body["expiresAt"], expires)
        listed = self.admin("GET", "/redeem-codes").body["codes"]
        self.assertEqual(len(listed), 1)
        self.assertEqual(listed[0]["expiresAt"], expires)
        self.assertEqual(listed[0]["status"], "available")

    def test_legacy_permanent_redeem_codes_are_expired(self) -> None:
        # 1) 历史永久码（expires_at <= 0）即使尚未重建，也按已过期展示且不可兑换
        created = self.admin(
            "POST", "/redeem-codes",
            json_body={"days": 30, "count": 2, "maxUses": 1, "expiresAt": self.future_ms(30)},
        )
        self.assertEqual(created.status, 201, created.body)
        legacy_code = created.body["codes"][0]
        legacy_id = created.body["ids"][0]
        restart_code = created.body["codes"][1]
        restart_id = created.body["ids"][1]
        with self.server.db.transaction() as conn:
            conn.execute("UPDATE redeem_codes SET expires_at = 0 WHERE id IN (?, ?)", (legacy_id, restart_id))

        listed = self.admin("GET", "/redeem-codes?status=expired")
        self.assertEqual({c["id"] for c in listed.body["codes"]}, {legacy_id, restart_id})
        self.assertEqual(listed.body["summary"]["expired"], 2)

        token, _ = self.login_ok("legacy-permanent@example.com")
        bad = self.api("POST", "/api/v1/pay/redeem", json_body={"code": legacy_code}, token=token)
        self.assert_error(bad, 400, "redeem_expired")

        # 2) 手动触发自检：历史永久码被置为当前时间到期，重复执行幂等
        reconciled = self.admin("POST", "/redeem-codes/reconcile", json_body={})
        self.assertEqual(reconciled.status, 200, reconciled.body)
        self.assertEqual(reconciled.body["expiredPermanentCodes"], 2)
        with self.server.db.transaction() as conn:
            rows = conn.execute(
                "SELECT id, expires_at FROM redeem_codes WHERE id IN (?, ?)", (legacy_id, restart_id)
            ).fetchall()
        self.assertEqual(len(rows), 2)
        for row in rows:
            self.assertGreater(int(row["expires_at"]), 0)
        self.assertEqual(self.admin("POST", "/redeem-codes/reconcile", json_body={}).body["expiredPermanentCodes"], 0)
        bad = self.api("POST", "/api/v1/pay/redeem", json_body={"code": legacy_code}, token=token)
        self.assert_error(bad, 400, "redeem_expired")

        # 3) 启动自检同样会失效历史永久码
        with self.server.db.transaction() as conn:
            conn.execute("UPDATE redeem_codes SET expires_at = 0 WHERE id = ?", (restart_id,))
        db_path = self.server.config.db_path
        second = self.start_server(pay_mock=True, admin_token=self.ADMIN, db_path=db_path)
        with second.server.db.transaction(immediate=False) as conn:
            row = conn.execute("SELECT expires_at FROM redeem_codes WHERE id = ?", (restart_id,)).fetchone()
        self.assertGreater(int(row["expires_at"]), 0)
        at_restart = http_request(
            second.base_url, "GET", "/api/v1/admin/redeem-codes?status=expired",
            headers={"X-Admin-Token": self.ADMIN},
        )
        self.assertIn(restart_id, [c["id"] for c in at_restart.body["codes"]])
        bad_restart = http_request(
            second.base_url, "POST", "/api/v1/pay/redeem",
            json_body={"code": restart_code}, token=token,
        )
        self.assert_error(bad_restart, 400, "redeem_expired")

    def test_reconcile_redeem_records_repairs_and_is_idempotent(self) -> None:
        token, user = self.login_ok("broken@example.com")
        created = self.admin("POST", "/redeem-codes", json_body={"days": 30, "count": 1, "maxUses": 1, "expiresAt": self.future_ms(), "note": "修复测试"})
        code = created.body["codes"][0]
        code_id = created.body["ids"][0]
        ok = self.api("POST", "/api/v1/pay/redeem", json_body={"code": code}, token=token)
        self.assertEqual(ok.status, 200, ok.body)
        expected_until = ok.body["proUntil"]

        # 模拟历史异常数据：发放记录丢失、用户 PRO 被清空、used_count 归零、兑换记录缺少天数 / 到期
        with self.server.db.transaction() as conn:
            conn.execute("DELETE FROM pro_grants WHERE user_id = ?", (user["id"],))
            conn.execute("UPDATE users SET pro_until = 0, pro_plan = '', pro_source = '' WHERE id = ?", (user["id"],))
            conn.execute("UPDATE redeem_codes SET used_count = 0 WHERE id = ?", (code_id,))
            conn.execute("UPDATE redeem_redemptions SET days = 0, pro_until_after = 0 WHERE code_id = ?", (code_id,))
        broken = self.admin("GET", f"/users/{user['id']}").body["user"]
        self.assertIs(broken["proActive"], False)

        repaired = self.admin("POST", "/redeem-codes/reconcile", json_body={})
        self.assertEqual(repaired.status, 200, repaired.body)
        self.assertEqual(repaired.body["fixedUsageCounts"], 1)
        self.assertEqual(len(repaired.body["repairedGrants"]), 1)
        entry = repaired.body["repairedGrants"][0]
        self.assertEqual(entry["userId"], user["id"])
        self.assertEqual(entry["codeId"], code_id)
        self.assertEqual(entry["days"], 30)
        self.assertEqual(entry["afterUntil"], expected_until)

        fixed = self.admin("GET", f"/users/{user['id']}").body["user"]
        self.assertIs(fixed["proActive"], True)
        self.assertEqual(fixed["proUntil"], expected_until)
        self.assertEqual(fixed["proPlan"], "redeem")
        self.assertEqual(fixed["proSource"], "redeem")
        self.assertEqual(fixed["proRemainingDays"], 30)
        self.assertEqual([g["source"] for g in fixed["proGrants"]], ["redeem"])
        self.assertEqual(fixed["proGrants"][0]["operator"], "reconcile")
        self.assertEqual(len(fixed["redeemRedemptions"]), 1)
        self.assertEqual(fixed["redeemRedemptions"][0]["days"], 30)
        self.assertEqual(fixed["redeemRedemptions"][0]["proUntilAfter"], expected_until)
        used_code = self.admin("GET", "/redeem-codes?status=used").body["codes"][0]
        self.assertEqual(used_code["id"], code_id)
        self.assertEqual(used_code["usedCount"], 1)

        # 再次执行幂等：不再重复发放
        again = self.admin("POST", "/redeem-codes/reconcile", json_body={})
        self.assertEqual(again.status, 200, again.body)
        self.assertEqual(again.body["fixedUsageCounts"], 0)
        self.assertEqual(again.body["repairedGrants"], [])
        self.assertEqual(self.admin("GET", f"/users/{user['id']}").body["user"]["proUntil"], expected_until)
        self.assertEqual(len(self.admin("GET", f"/users/{user['id']}").body["user"]["proGrants"]), 1)

    def test_startup_reconcile_heals_missing_grant(self) -> None:
        token, user = self.login_ok("startup@example.com")
        created = self.admin("POST", "/redeem-codes", json_body={"days": 10, "count": 1, "maxUses": 1, "expiresAt": self.future_ms(10)})
        code = created.body["codes"][0]
        code_id = created.body["ids"][0]
        ok = self.api("POST", "/api/v1/pay/redeem", json_body={"code": code}, token=token)
        self.assertEqual(ok.status, 200, ok.body)
        expected_until = ok.body["proUntil"]
        db_path = self.server.config.db_path
        with self.server.db.transaction() as conn:
            conn.execute("DELETE FROM pro_grants WHERE user_id = ?", (user["id"],))
            conn.execute("UPDATE users SET pro_until = 0, pro_plan = '', pro_source = '' WHERE id = ?", (user["id"],))
            conn.execute("UPDATE redeem_redemptions SET days = 0, pro_until_after = 0 WHERE code_id = ?", (code_id,))
        # 同一数据库重新启动服务：启动自检应自动补发并回填记录
        second = self.start_server(pay_mock=True, admin_token=self.ADMIN, db_path=db_path)
        detail = http_request(
            second.base_url, "GET", f"/api/v1/admin/users/{user['id']}",
            headers={"X-Admin-Token": self.ADMIN},
        )
        self.assertEqual(detail.status, 200, detail.body)
        u = detail.body["user"]
        self.assertIs(u["proActive"], True)
        self.assertEqual(u["proUntil"], expected_until)
        self.assertEqual(u["redeemRedemptions"][0]["days"], 10)
        self.assertEqual(u["redeemRedemptions"][0]["proUntilAfter"], expected_until)

    def test_admin_user_detail_shows_collected_activity(self) -> None:
        token, user = self.login_ok("activity-admin@example.com")
        payload = {
            "schema": 1,
            "favorites": [{"id": "book-1", "title": "小王子"}],
            "likes": {
                "comments": [{"resourceId": "book-1", "commentId": "c1"}],
                "collections": [{"id": "k1", "text": "句子"}],
            },
            "comments": [{"resourceId": "book-1", "id": "c1", "text": "好听"}],
            "ratings": [{"resourceId": "book-1", "stars": 5}, {"resourceId": "book-2", "stars": 4}],
            "collections": [{"id": "k1", "text": "句子"}],
        }
        put = self.api("PUT", "/api/v1/account/activity", json_body=payload, token=token)
        self.assertEqual(put.status, 200, put.body)

        stats = self.admin("GET", "/stats").body["stats"]
        self.assertEqual(stats["activityUsers"], 1)
        self.assertEqual(stats["activityBytes"], put.body["bytes"])

        detail = self.admin("GET", f"/users/{user['id']}")
        self.assertEqual(detail.status, 200, detail.body)
        u = detail.body["user"]
        self.assertEqual(u["activity"], payload)
        self.assertEqual(u["activityUpdatedAt"], put.body["updatedAt"])
        self.assertEqual(u["activityBytes"], put.body["bytes"])
        self.assertEqual(
            u["activitySummary"],
            {
                "favorites": 1, "comments": 1, "likedComments": 1,
                "likedCollections": 1, "ratings": 2, "collections": 1,
            },
        )
        # A user with no activity still returns an empty summary.
        _, other = self.login_ok("activity-empty@example.com")
        other_detail = self.admin("GET", f"/users/{other['id']}").body["user"]
        self.assertIsNone(other_detail["activity"])
        self.assertEqual(other_detail["activityUpdatedAt"], 0)
        self.assertEqual(other_detail["activitySummary"]["favorites"], 0)

        deleted = self.admin("DELETE", f"/users/{user['id']}")
        self.assertEqual(deleted.status, 200, deleted.body)
        with self.server.db.transaction(immediate=False) as conn:
            self.assertEqual(conn.execute("SELECT COUNT(*) FROM user_activity").fetchone()[0], 0)

    def test_admin_orders_and_user_search_disable_delete(self) -> None:
        token, user = self.login_ok("orders@example.com", nickname="订单用户")
        order = self.api("POST", "/api/v1/pay/orders", json_body={"plan": "year"}, token=token).body["order"]
        self.api("POST", f"/api/v1/pay/mock/{order['orderId']}", token=token)
        stats = self.admin("GET", "/stats").body["stats"]
        self.assertEqual(stats["proUsers"], 1)
        self.assertEqual(stats["paidOrders"], 1)
        self.assertEqual(stats["revenueFen"], 6000)
        self.assertEqual(stats["paidOrders7d"], 1)

        orders = self.admin("GET", "/orders?status=paid&q=orders%40example.com")
        self.assertEqual(orders.status, 200, orders.body)
        self.assertEqual(orders.body["total"], 1)
        o = orders.body["orders"][0]
        self.assertEqual(o["orderId"], order["orderId"])
        self.assertEqual(o["email"], "orders@example.com")
        self.assertEqual(o["amountFen"], 6000)

        found = self.admin("GET", "/users?q=orders")
        self.assertEqual(found.body["total"], 1)
        self.assertEqual(found.body["users"][0]["paidFen"], 6000)

        disabled = self.admin("POST", f"/users/{user['id']}/disable", json_body={"disabled": True})
        self.assertEqual(disabled.body["user"]["disabled"], True)
        self.assert_error(self.api("GET", "/api/v1/auth/me", token=token), 401, "unauthorized")
        self.admin("POST", f"/users/{user['id']}/disable", json_body={"disabled": False})
        deleted = self.admin("DELETE", f"/users/{user['id']}")
        self.assertEqual(deleted.status, 200)
        self.assert_error(self.admin("GET", f"/users/{user['id']}"), 404, "user_not_found")

    def test_admin_page_served_with_csp(self) -> None:
        page = self.api("GET", "/admin")
        self.assertEqual(page.status, 200)
        self.assertIn("text/html", page.headers.get("content-type", ""))
        csp = page.headers.get("content-security-policy", "")
        self.assertIn("script-src 'unsafe-inline'", csp)
        self.assertIn("frame-ancestors 'none'", csp)
        admin_html = page.raw.decode("utf-8")
        self.assertIn("运营后台", admin_html)
        self.assertIn("赞助核验", admin_html)
        self.assertIn("tab-sponsor", admin_html)
        self.assertIn("loadSponsor", admin_html)
        for text in (
            "proSummary", "redeemSummary", "redemptionRows", "reconcileRedeem",
            "校验并修复兑换记录", "会员兑换记录明细", "本机保存的最近生成批次",
            "proRemainingDays", "剩余时长", "用户行为数据", "activitySummary", "已收集行为",
            "有效天数（必填", "不支持永久有效", 'id="rExp" type="number" min="1" max="3650"',
        ):
            self.assertIn(text, admin_html)
        # 兑换码不再支持永久有效：后台表单与生成结果中不得再出现旧的「永久」选项 / 话术
        self.assertNotIn("0 = 永久", admin_html)
        self.assertNotIn("，永久有效", admin_html)
        self.assertNotIn("body.expiresAt=Date.now()", admin_html)  # 必须总是携带 expiresAt
        self.assertIn("expiresAt:Date.now()+expDays*86400000", admin_html)


# ---------------------------------------------------------------------------
# Config
# ---------------------------------------------------------------------------


class ConfigTests(unittest.TestCase):
    def test_defaults(self) -> None:
        cfg = Config()
        self.assertEqual(cfg.port, 8787)
        self.assertFalse(cfg.dev_mode)
        self.assertEqual(cfg.max_devices, 3)
        self.assertEqual(cfg.wechat_pay_mode, "h5")
        self.assertEqual(cfg.wechat_notify_url, "")
        self.assertFalse(cfg.pay_mock)
        self.assertFalse(cfg.sponsor_qr_enabled)
        self.assertFalse(cfg.wechat_configured)

    def test_mock_requires_dev_mode(self) -> None:
        with self.assertRaises(ValueError):
            Config.from_env({"NOMI_DEV_MODE": "0", "NOMI_PAY_MOCK": "1"})
        cfg = Config.from_env({"NOMI_DEV_MODE": "1", "NOMI_PAY_MOCK": "1"})
        self.assertTrue(cfg.pay_mock)

    def test_overrides_and_validation(self) -> None:
        cfg = Config.from_env(
            {
                "NOMI_HOST": "0.0.0.0",
                "NOMI_PORT": "9999",
                "NOMI_MAX_DEVICES": "5",
                "NOMI_WECHAT_PAY_MODE": "native",
                "NOMI_WECHAT_MCHID": "1900000001",
            }
        )
        self.assertEqual(cfg.port, 9999)
        self.assertEqual(cfg.max_devices, 5)
        self.assertEqual(cfg.wechat_pay_mode, "native")
        self.assertEqual(
            cfg.wechat_notify_url,
            "https://nomi-reader.duckdns.org/api/v1/pay/wechat/notify",
        )
        self.assertFalse(cfg.wechat_configured)
        self.assertFalse(cfg.sponsor_qr_enabled)
        self.assertTrue(Config.from_env({"NOMI_SPONSOR_QR_ENABLED": "1"}).sponsor_qr_enabled)
        with self.assertRaises(ValueError):
            Config.from_env({"NOMI_WECHAT_PAY_MODE": "jsapi"})
        with self.assertRaises(ValueError):
            Config.from_env({"NOMI_MAX_DEVICES": "-1"})

    def test_temp_wechat_provider_signature_if_cryptography_available(self) -> None:
        """Exercise WeChatPayProvider notification verification when cryptography is importable."""
        try:
            from cryptography import x509
            from cryptography.hazmat.primitives import hashes, serialization
            from cryptography.hazmat.primitives.asymmetric import padding, rsa
            from cryptography.hazmat.primitives.ciphers.aead import AESGCM
            from cryptography.x509.oid import NameOID
        except ImportError:
            self.skipTest("cryptography not installed in this environment")
        import base64
        import tempfile

        with tempfile.TemporaryDirectory() as td:
            td_path = Path(td)
            key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
            subject = x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, "wechatpay-test")])
            now = datetime.now(timezone.utc)
            cert = (
                x509.CertificateBuilder()
                .subject_name(subject)
                .issuer_name(subject)
                .public_key(key.public_key())
                .serial_number(x509.random_serial_number())
                .not_valid_before(now - timedelta(days=1))
                .not_valid_after(now + timedelta(days=365))
                .sign(key, hashes.SHA256())
            )
            priv_path = td_path / "merchant.pem"
            cert_path = td_path / "platform.pem"
            priv_path.write_bytes(
                key.private_bytes(
                    serialization.Encoding.PEM,
                    serialization.PrivateFormat.PKCS8,
                    serialization.NoEncryption(),
                )
            )
            cert_path.write_bytes(cert.public_bytes(serialization.Encoding.PEM))
            api_v3_key = "0123456789abcdef0123456789abcdef"
            cfg = Config(
                wechat_mchid="1900000001",
                wechat_appid="wx1234567890abcdef",
                wechat_api_v3_key=api_v3_key,
                wechat_merchant_serial="MERCHANTSERIAL",
                wechat_private_key_path=str(priv_path),
                wechat_platform_cert_path=str(cert_path),
                wechat_notify_url="https://nomi-reader.duckdns.org/api/v1/pay/wechat/notify",
            )
            provider = nomi_server.WeChatPayProvider(cfg)

            resource_plain = {
                "mchid": "1900000001",
                "appid": "wx1234567890abcdef",
                "out_trade_no": "N20260101000000ABCD1234",
                "transaction_id": "4200000000202601010000000001",
                "trade_state": "SUCCESS",
                "amount": {"total": 660, "payer_total": 660, "currency": "CNY"},
            }
            nonce = "abcdefghijkl"
            aad = "transaction"
            ciphertext = AESGCM(api_v3_key.encode()).encrypt(
                nonce.encode(), json.dumps(resource_plain).encode("utf-8"), aad.encode()
            )
            envelope = json.dumps(
                {
                    "event_type": "TRANSACTION.SUCCESS",
                    "resource": {
                        "algorithm": "AEAD_AES_256_GCM",
                        "ciphertext": base64.b64encode(ciphertext).decode("ascii"),
                        "associated_data": aad,
                        "nonce": nonce,
                    },
                }
            ).encode("utf-8")
            ts = str(int(time.time()))
            sig_nonce = "notifynonce"
            message = ts.encode() + b"\n" + sig_nonce.encode() + b"\n" + envelope + b"\n"
            signature = base64.b64encode(
                key.sign(message, padding.PKCS1v15(), hashes.SHA256())
            ).decode("ascii")
            headers = {
                "Wechatpay-Signature": signature,
                "Wechatpay-Timestamp": ts,
                "Wechatpay-Nonce": sig_nonce,
                "Wechatpay-Serial": format(cert.serial_number, "X"),
            }
            parsed = provider.parse_notification(headers, envelope)
            self.assertEqual(parsed["event_type"], "TRANSACTION.SUCCESS")
            self.assertEqual(parsed["resource"]["out_trade_no"], "N20260101000000ABCD1234")
            tampered = dict(headers)
            tampered["Wechatpay-Nonce"] = "other"
            with self.assertRaises(nomi_server.PayError):
                provider.parse_notification(tampered, envelope)


if __name__ == "__main__":
    unittest.main()
