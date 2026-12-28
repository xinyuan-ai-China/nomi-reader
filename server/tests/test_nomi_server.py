"""End-to-end tests for the stdlib-only Nomi account/sync server.

Tests talk to real ephemeral HTTP servers (port 0, temp DB) using urllib.
No third-party dependencies. Run from the repo root with::

    python -m unittest discover -s server/tests -v
"""

from __future__ import annotations

import concurrent.futures
import hashlib
import json
import logging
import os
import email.policy
import email.parser
import re
import socket
import socketserver
import subprocess
import sys
import tempfile
import threading
import time
import unittest
import urllib.error
import urllib.request
from pathlib import Path
from typing import Any
from unittest import mock

REPO_ROOT = Path(__file__).resolve().parents[2]
if str(REPO_ROOT) not in sys.path:
    sys.path.insert(0, str(REPO_ROOT))

import server.nomi_server as nomi_server  # noqa: E402
from server.nomi_server import (  # noqa: E402
    DEFAULT_PBKDF2_ITERATIONS,
    SYNC_BODY_LIMIT,
    Config,
    NomiServer,
    hash_password,
    verify_password,
)

nomi_logger = logging.getLogger("nomi")

# Fast but still real PBKDF2 for most tests. The shipped default (210000) is
# asserted by the security/config tests and used in the CLI test.
TEST_PBKDF2_ITERATIONS = 20_000

_UNSET = object()

EMAIL_RE = re.compile(r"^[^@\s]+@[^@\s]+\.[^@\s]+$")
CODE_RE = re.compile(r"^[0-9]{6}$")
USER_ID_RE = re.compile(r"^u_[0-9a-f]{8}$")

USER_KEYS = {"id", "email", "nickname", "signature", "emailVerified", "createdAt", "updatedAt"}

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
    # Ignore system proxy settings for localhost tests.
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


class FailingMailer:
    def __init__(self, message: str = "smtp down 测试细节") -> None:
        self.message = message
        self.calls = 0

    def send_code(self, to_email: str, purpose: str, code: str, ttl_seconds: int) -> None:
        self.calls += 1
        raise ConnectionRefusedError(self.message)


def _other_code(code: str) -> str:
    """A valid-format 6-digit code that differs from ``code``."""
    return "000000" if code != "000000" else "000001"


class _FakeSmtpHandler(socketserver.StreamRequestHandler):
    """Minimal plain-SMTP server for exercising SmtpMailer end to end."""

    def _reply(self, line: str) -> None:
        self.wfile.write((line + "\r\n").encode("ascii"))

    def handle(self) -> None:
        self._reply("220 fake ESMTP ready")
        while True:
            raw = self.rfile.readline()
            if not raw:
                break
            command = raw.decode("ascii", "replace").strip()
            upper = command.upper()
            if upper.startswith("EHLO") or upper.startswith("HELO"):
                self.wfile.write(b"250-fake.example.test\r\n250 OK\r\n")
            elif upper.startswith("MAIL FROM") or upper.startswith("RCPT TO"):
                self._reply("250 OK")
            elif upper == "DATA":
                self._reply("354 End data with <CR><LF>.<CR><LF>")
                chunks: list[bytes] = []
                while True:
                    line = self.rfile.readline()
                    if not line or line in (b".\r\n", b".\n"):
                        break
                    chunks.append(line)
                self.server.messages.append(b"".join(chunks))  # type: ignore[attr-defined]
                self._reply("250 OK queued")
            elif upper.startswith("QUIT"):
                self._reply("221 Bye")
                break
            else:
                self._reply("250 OK")


class FakeSmtpServer(socketserver.ThreadingTCPServer):
    allow_reuse_address = True
    daemon_threads = True

    def __init__(self) -> None:
        super().__init__(("127.0.0.1", 0), _FakeSmtpHandler)
        self.messages: list[bytes] = []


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

    def start_server(
        self, *, mailer: Any = None, clock: Any = None, **overrides: Any
    ) -> Harness:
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

    def register_ok(
        self, email: str, password: str = "secret123", nickname: str = "听雨的人"
    ) -> tuple[str, dict[str, Any]]:
        code_response = self.request_code(email, "register")
        self.assertEqual(code_response.status, 200, code_response.body)
        self.assertIn("devCode", code_response.body)
        response = self.api(
            "POST",
            "/api/v1/auth/register",
            json_body={
                "email": email,
                "code": code_response.body["devCode"],
                "password": password,
                "nickname": nickname,
            },
        )
        self.assertEqual(response.status, 201, response.body)
        return response.body["token"], response.body["user"]

    def login(self, email: Any, password: Any) -> ApiResponse:
        return self.api(
            "POST", "/api/v1/auth/login", json_body={"email": email, "password": password}
        )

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
        self.assertIsInstance(user["email"], str)
        self.assertEqual(user["email"], user["email"].lower())
        self.assertRegex(user["email"], EMAIL_RE)
        self.assertIsInstance(user["nickname"], str)
        self.assertIsInstance(user["signature"], str)
        self.assertIs(user["emailVerified"], True)
        self.assertIsInstance(user["createdAt"], int)
        self.assertIsInstance(user["updatedAt"], int)
        self.assertGreaterEqual(user["updatedAt"], user["createdAt"])
        self.assertLess(user["createdAt"], 10**14)


# ---------------------------------------------------------------------------
# Health, email codes, registration
# ---------------------------------------------------------------------------


class HealthAndEmailCodeTests(ServerTestCase):
    def test_health_dev_mode(self) -> None:
        response = self.api("GET", "/api/v1/health")
        self.assertEqual(response.status, 200)
        self.assertEqual(
            response.body,
            {
                "ok": True,
                "service": "nomi-account",
                "mailConfigured": False,
                "devMode": True,
            },
        )
        self.assertIn("application/json", response.headers["content-type"])

    def test_email_code_validation_and_dev_logging(self) -> None:
        invalid_emails = [
            None,
            123,
            "",
            "   ",
            "not-an-email",
            "a@b",
            "a@example",
            "a@example.",
            "@example.com",
            "user@@example.com",
            "user name@example.com",
            ".dot@example.com",
            "dot.@example.com",
            "two..dots@example.com",
            "user@-example.com",
            "user@example-.com",
            "user@exa_mple.com",
            "用户@example.com",
            "user@例子.测试",
            "a" * 65 + "@example.com",
            "a@" + "b" * 64 + ".com",
        ]
        for bad_email in invalid_emails:
            with self.subTest(email=bad_email):
                response = self.request_code(bad_email, "register")
                self.assert_error(response, 400, "invalid_email")

        # Invalid purposes.
        for purpose in [None, "", "REGISTER", 123]:
            with self.subTest(purpose=purpose):
                response = self.api(
                    "POST",
                    "/api/v1/auth/email-code",
                    json_body={"email": "new@example.com", "purpose": purpose},
                )
                self.assert_error(response, 400, "invalid_purpose")

        # Valid emails are normalized (trim + lowercase) and return devCode.
        response = self.request_code("  New.User+Tag@Example.COM  ", "register")
        self.assertEqual(response.status, 200, response.body)
        self.assertEqual(set(response.body.keys()), {"ok", "expiresIn", "devCode"})
        self.assertIs(response.body["ok"], True)
        self.assertEqual(response.body["expiresIn"], 600)
        self.assertRegex(response.body["devCode"], CODE_RE)

        with self.server.db.transaction(immediate=False) as conn:
            rows = conn.execute(
                "SELECT email, purpose, user_id, active, used FROM email_codes"
            ).fetchall()
        self.assertEqual(len(rows), 1)
        self.assertEqual(rows[0]["email"], "new.user+tag@example.com")
        self.assertEqual(rows[0]["purpose"], "register")
        self.assertIsNone(rows[0]["user_id"])
        self.assertEqual((rows[0]["active"], rows[0]["used"]), (1, 0))

        # Dev mode writes the code to the server log (stderr via logger).
        with self.assertLogs("nomi", level="WARNING") as captured:
            logged = self.request_code("logme@example.com", "register")
        self.assertEqual(logged.status, 200, logged.body)
        self.assertIn(logged.body["devCode"], "\n".join(captured.output))

    def test_register_validation_and_success(self) -> None:
        email = "  New.User+Tag@Example.COM  "
        code_response = self.request_code(email, "register")
        self.assertEqual(code_response.status, 200, code_response.body)
        code = code_response.body["devCode"]
        normalized = "new.user+tag@example.com"

        # Validation errors do not consume the code.
        cases = [
            ({"email": "bad-email", "code": code, "password": "secret123", "nickname": "昵称"}, "invalid_email"),
            ({"email": normalized, "code": code, "password": "12345", "nickname": "昵称"}, "invalid_password"),
            ({"email": normalized, "code": code, "password": 123456, "nickname": "昵称"}, "invalid_password"),
            ({"email": normalized, "code": code, "password": "x" * 257, "nickname": "昵称"}, "invalid_password"),
            ({"email": normalized, "code": code, "password": "secret123", "nickname": "   "}, "invalid_nickname"),
            ({"email": normalized, "code": code, "password": "secret123", "nickname": ""}, "invalid_nickname"),
            ({"email": normalized, "code": code, "password": "secret123", "nickname": "x" * 31}, "invalid_nickname"),
            ({"email": normalized, "code": code, "password": "secret123", "nickname": 123}, "invalid_nickname"),
            ({"email": normalized, "code": code, "password": "secret123"}, "invalid_nickname"),
            ({"email": normalized, "code": "12345", "password": "secret123", "nickname": "昵称"}, "invalid_code"),
            ({"email": normalized, "code": "12ab56", "password": "secret123", "nickname": "昵称"}, "invalid_code"),
            ({"email": normalized, "code": 123456, "password": "secret123", "nickname": "昵称"}, "invalid_code"),
            ({"email": normalized, "code": None, "password": "secret123", "nickname": "昵称"}, "invalid_code"),
            ({"email": normalized, "password": "secret123", "nickname": "昵称"}, "invalid_code"),
        ]
        for body, expected_code in cases:
            with self.subTest(body=body):
                response = self.api("POST", "/api/v1/auth/register", json_body=body)
                self.assert_error(response, 400, expected_code)

        # Wrong (but well-formed) code counts an attempt and is rejected.
        wrong = _other_code(code)
        response = self.api(
            "POST",
            "/api/v1/auth/register",
            json_body={
                "email": normalized,
                "code": wrong,
                "password": "secret123",
                "nickname": "听雨的人",
            },
        )
        self.assert_error(response, 400, "invalid_code")

        before = int(time.time() * 1000)
        response = self.api(
            "POST",
            "/api/v1/auth/register",
            json_body={
                "email": email,
                "code": code,
                "password": "secret123",
                "nickname": "  听雨的人  ",
            },
        )
        after = int(time.time() * 1000)
        self.assertEqual(response.status, 201, response.body)
        body = response.body
        self.assertEqual(set(body.keys()), {"ok", "token", "expiresAt", "user"})
        self.assertIs(body["ok"], True)
        self.assertIsInstance(body["token"], str)
        self.assertGreaterEqual(len(body["token"]), 32)
        month_ms = 30 * 86_400_000
        self.assertGreaterEqual(body["expiresAt"], before + month_ms)
        self.assertLessEqual(body["expiresAt"], after + month_ms)
        user = body["user"]
        self.assert_user_shape(user)
        self.assertEqual(user["email"], normalized)
        self.assertEqual(user["nickname"], "听雨的人")
        self.assertEqual(user["signature"], "")
        self.assertIs(user["emailVerified"], True)
        self.assertGreaterEqual(user["createdAt"], before)
        self.assertLessEqual(user["createdAt"], after)
        self.assertEqual(user["createdAt"], user["updatedAt"])

        # Code is one-time: replaying it fails even though the email now exists
        # (the duplicate-email check runs before code verification -> 409).
        replay = self.api(
            "POST",
            "/api/v1/auth/register",
            json_body={
                "email": normalized,
                "code": code,
                "password": "secret123",
                "nickname": "听雨的人",
            },
        )
        self.assert_error(replay, 409, "email_registered", "该邮箱已注册，请直接登录")

    def test_register_existing_email_returns_409(self) -> None:
        self.register_ok("taken@example.com")

        # Asking for a register code for an existing email is a 409.
        response = self.request_code("TAKEN@Example.com", "register")
        self.assert_error(response, 409, "email_registered", "该邮箱已注册，请直接登录")

        # Even if a valid register code were somehow presented, the register
        # endpoint itself must reject a duplicate email.
        forced_code = "654321"
        now = int(time.time() * 1000)
        with self.server.db.transaction() as conn:
            conn.execute(
                "INSERT INTO email_codes(email, purpose, user_id, code_hash, "
                "created_at, expires_at, attempts, used, active) "
                "VALUES (?, 'register', NULL, ?, ?, ?, 0, 0, 1)",
                (
                    "taken@example.com",
                    self.server.hash_code("register", "taken@example.com", None, forced_code),
                    now,
                    now + 600_000,
                ),
            )
        response = self.api(
            "POST",
            "/api/v1/auth/register",
            json_body={
                "email": "  Taken@Example.com ",
                "code": forced_code,
                "password": "secret123",
                "nickname": "重复用户",
            },
        )
        self.assert_error(response, 409, "email_registered", "该邮箱已注册，请直接登录")

    def test_email_code_purpose_rules_and_auth(self) -> None:
        token_a, user_a = self.register_ok("a@example.com")
        token_b, _ = self.register_ok("b@example.com")

        # register: existing email -> 409
        r = self.request_code("a@example.com", "register")
        self.assert_error(r, 409, "email_registered", "该邮箱已注册，请直接登录")

        # reset: unknown email -> 404; existing email -> 200
        r = self.request_code("nobody@example.com", "reset")
        self.assert_error(r, 404, "email_not_registered", "该邮箱尚未注册")
        r = self.request_code("a@example.com", "reset")
        self.assertEqual(r.status, 200, r.body)
        self.assertRegex(r.body["devCode"], CODE_RE)

        # change_email / delete require a valid Bearer token.
        for purpose, email in [("change_email", "c@example.com"), ("delete", "a@example.com")]:
            r = self.request_code(email, purpose)
            self.assert_error(r, 401, "unauthorized")
            r = self.request_code(email, purpose, token="not-a-real-token")
            self.assert_error(r, 401, "unauthorized")
            r = self.api(
                "POST",
                "/api/v1/auth/email-code",
                json_body={"email": email, "purpose": purpose},
                headers={"Authorization": "Basic dXNlcjpwYXNz"},
            )
            self.assert_error(r, 401, "unauthorized")
            r = self.api(
                "POST",
                "/api/v1/auth/email-code",
                json_body={"email": email, "purpose": purpose},
                headers={"Authorization": "Bearer "},
            )
            self.assert_error(r, 401, "unauthorized")

        # change_email: new email must not be registered.
        r = self.request_code("b@example.com", "change_email", token=token_a)
        self.assert_error(r, 409, "email_registered")
        r = self.request_code("a@example.com", "change_email", token=token_a)
        self.assert_error(r, 409, "email_registered")
        r = self.request_code("  C@Example.com  ", "change_email", token=token_a)
        self.assertEqual(r.status, 200, r.body)
        self.assertRegex(r.body["devCode"], CODE_RE)
        with self.server.db.transaction(immediate=False) as conn:
            row = conn.execute(
                "SELECT email, user_id, purpose FROM email_codes WHERE purpose = 'change_email'"
            ).fetchone()
        self.assertEqual(row["email"], "c@example.com")
        self.assertEqual(row["user_id"], user_a["id"])
        self.assertEqual(row["purpose"], "change_email")

        # delete: email must equal the current account email (case-insensitive).
        r = self.request_code("b@example.com", "delete", token=token_a)
        self.assert_error(r, 400, "email_mismatch")
        r = self.request_code("  A@Example.COM ", "delete", token=token_a)
        self.assertEqual(r.status, 200, r.body)
        self.assertRegex(r.body["devCode"], CODE_RE)
        # token_b unaffected.
        self.assertEqual(self.api("GET", "/api/v1/auth/me", token=token_b).status, 200)

    def test_email_code_cooldown_429(self) -> None:
        clock = FakeClock()
        self.start_server(code_cooldown_seconds=60, clock=clock)
        t0 = clock.now

        first = self.request_code("cool@example.com", "register")
        self.assertEqual(first.status, 200, first.body)
        self.assertRegex(first.body["devCode"], CODE_RE)

        # Immediate retry -> 429 with a human-readable Chinese wait time.
        second = self.request_code("cool@example.com", "register")
        self.assert_error(second, 429, "rate_limited")
        self.assertIn("60 秒", second.body["error"])
        self.assertEqual(second.headers.get("retry-after"), "60")

        # Same email but different purpose is tracked separately (reset here).
        self.register_ok("cool2@example.com")  # distinct email, unaffected
        other_purpose = self.request_code("cool2@example.com", "reset")
        self.assertEqual(other_purpose.status, 200, other_purpose.body)
        reset_retry = self.request_code("cool2@example.com", "reset")
        self.assert_error(reset_retry, 429, "rate_limited")
        self.assertEqual(reset_retry.headers.get("retry-after"), "60")

        # Normalization applies to the cooldown key too.
        upper_retry = self.request_code("  COOL@Example.com ", "register")
        self.assert_error(upper_retry, 429, "rate_limited")

        # 59 seconds later -> 1 second remaining.
        clock.advance(59_000)
        almost = self.request_code("cool@example.com", "register")
        self.assert_error(almost, 429, "rate_limited")
        self.assertIn("1 秒", almost.body["error"])
        self.assertEqual(almost.headers.get("retry-after"), "1")

        # At exactly 60 seconds -> allowed; the previous unused code is replaced.
        clock.advance(1_000)
        replacement_value = 222222 if first.body["devCode"] != "222222" else 333333
        with mock.patch.object(nomi_server.secrets, "randbelow", return_value=replacement_value):
            third = self.request_code("cool@example.com", "register")
        self.assertEqual(third.status, 200, third.body)
        self.assertNotEqual(third.body["devCode"], first.body["devCode"])
        self.assertEqual(third.body["devCode"], f"{replacement_value:06d}")

        with self.server.db.transaction(immediate=False) as conn:
            rows = conn.execute(
                "SELECT created_at, used, active FROM email_codes "
                "WHERE email = 'cool@example.com' AND purpose = 'register' ORDER BY id"
            ).fetchall()
        self.assertEqual(len(rows), 2)
        self.assertEqual((rows[0]["used"], rows[0]["active"]), (1, 0))
        self.assertEqual((rows[1]["used"], rows[1]["active"]), (0, 1))
        self.assertEqual(rows[0]["created_at"], t0)
        self.assertEqual(rows[1]["created_at"], t0 + 60_000)

        # The replaced (older) code no longer registers; the new one does.
        older_attempt = self.api(
            "POST",
            "/api/v1/auth/register",
            json_body={
                "email": "cool@example.com",
                "code": first.body["devCode"],
                "password": "secret123",
                "nickname": "冷静用户",
            },
        )
        self.assert_error(older_attempt, 400, "invalid_code")
        newer = self.api(
            "POST",
            "/api/v1/auth/register",
            json_body={
                "email": "cool@example.com",
                "code": third.body["devCode"],
                "password": "secret123",
                "nickname": "冷静用户",
            },
        )
        self.assertEqual(newer.status, 201, newer.body)

    def test_code_max_attempts_and_one_time_use(self) -> None:
        # Case 1: 5 wrong attempts lock the code even if the right code follows.
        email = "lock@example.com"
        code = self.request_code(email, "register").body["devCode"]
        wrong = _other_code(code)
        for attempt in range(1, 5):
            r = self.api(
                "POST",
                "/api/v1/auth/register",
                json_body={"email": email, "code": wrong, "password": "secret123", "nickname": "用户"},
            )
            self.assert_error(r, 400, "invalid_code")
            with self.server.db.transaction(immediate=False) as conn:
                row = conn.execute(
                    "SELECT attempts, used FROM email_codes WHERE email = ? ORDER BY id DESC LIMIT 1",
                    (email,),
                ).fetchone()
            self.assertEqual((row["attempts"], row["used"]), (attempt, 0))

        fifth_wrong = self.api(
            "POST",
            "/api/v1/auth/register",
            json_body={"email": email, "code": wrong, "password": "secret123", "nickname": "用户"},
        )
        self.assert_error(fifth_wrong, 400, "invalid_code")
        self.assertIn("次数过多", fifth_wrong.body["error"])
        with self.server.db.transaction(immediate=False) as conn:
            row = conn.execute(
                "SELECT attempts, used FROM email_codes WHERE email = ? ORDER BY id DESC LIMIT 1",
                (email,),
            ).fetchone()
        self.assertEqual((row["attempts"], row["used"]), (5, 1))

        # Correct code after lockout is rejected.
        after_lock = self.api(
            "POST",
            "/api/v1/auth/register",
            json_body={"email": email, "code": code, "password": "secret123", "nickname": "用户"},
        )
        self.assert_error(after_lock, 400, "invalid_code")
        self.assertIn("次数过多", after_lock.body["error"])

        # Case 2: the 5th attempt may still succeed (4 wrong + 1 right).
        email2 = "fifth@example.com"
        code2 = self.request_code(email2, "register").body["devCode"]
        wrong2 = _other_code(code2)
        for _ in range(4):
            r = self.api(
                "POST",
                "/api/v1/auth/register",
                json_body={"email": email2, "code": wrong2, "password": "secret123", "nickname": "用户"},
            )
            self.assert_error(r, 400, "invalid_code")
        success = self.api(
            "POST",
            "/api/v1/auth/register",
            json_body={"email": email2, "code": code2, "password": "secret123", "nickname": "第五次"},
        )
        self.assertEqual(success.status, 201, success.body)
        self.assertEqual(success.body["user"]["nickname"], "第五次")

    def test_code_expiry_with_zero_ttl(self) -> None:
        self.start_server(code_ttl_seconds=0)
        code_response = self.request_code("expire@example.com", "register")
        self.assertEqual(code_response.status, 200, code_response.body)
        self.assertEqual(code_response.body["expiresIn"], 0)
        r = self.api(
            "POST",
            "/api/v1/auth/register",
            json_body={
                "email": "expire@example.com",
                "code": code_response.body["devCode"],
                "password": "secret123",
                "nickname": "过期用户",
            },
        )
        self.assert_error(r, 400, "invalid_code")
        self.assertIn("过期", r.body["error"])
        with self.server.db.transaction(immediate=False) as conn:
            row = conn.execute(
                "SELECT used, active FROM email_codes WHERE email = 'expire@example.com'"
            ).fetchone()
        self.assertEqual((row["used"], row["active"]), (1, 0))

    def test_mail_not_configured_returns_503(self) -> None:
        self.start_server(dev_mode=False)
        health = self.api("GET", "/api/v1/health")
        self.assertEqual(health.status, 200)
        self.assertEqual(
            health.body,
            {"ok": True, "service": "nomi-account", "mailConfigured": False, "devMode": False},
        )
        r = self.request_code("someone@example.com", "register")
        self.assert_error(
            r, 503, "mail_not_configured", "邮件服务未配置，请联系管理员"
        )
        # Validation still happens first.
        r = self.request_code("not-an-email", "register")
        self.assert_error(r, 400, "invalid_email")
        with self.server.db.transaction(immediate=False) as conn:
            count = conn.execute("SELECT COUNT(*) AS n FROM email_codes").fetchone()["n"]
        self.assertEqual(count, 0)


# ---------------------------------------------------------------------------
# Auth sessions, passwords, profile, email change, reset, delete
# ---------------------------------------------------------------------------


class AccountFlowTests(ServerTestCase):
    def test_login_me_logout_and_invalid_tokens(self) -> None:
        register_token, user = self.register_ok("user@example.com")

        # Login failures.
        self.assert_error(
            self.login("user@example.com", "wrong-password"),
            401,
            "invalid_credentials",
            "邮箱或密码不正确",
        )
        self.assert_error(
            self.login("unknown@example.com", "secret123"),
            401,
            "invalid_credentials",
            "邮箱或密码不正确",
        )
        self.assert_error(self.login("bad-email", "secret123"), 400, "invalid_email")
        self.assert_error(
            self.api("POST", "/api/v1/auth/login", json_body={"email": "user@example.com"}),
            400,
            "invalid_password",
        )
        self.assert_error(
            self.api(
                "POST",
                "/api/v1/auth/login",
                json_body={"email": "user@example.com", "password": 123456},
            ),
            400,
            "invalid_password",
        )

        # Login success (email is normalized).
        before = int(time.time() * 1000)
        login = self.login("  USER@Example.COM ", "secret123")
        after = int(time.time() * 1000)
        self.assertEqual(login.status, 200, login.body)
        self.assertEqual(set(login.body.keys()), {"ok", "token", "expiresAt", "user"})
        self.assertIs(login.body["ok"], True)
        self.assertNotEqual(login.body["token"], register_token)
        month_ms = 30 * 86_400_000
        self.assertGreaterEqual(login.body["expiresAt"], before + month_ms)
        self.assertLessEqual(login.body["expiresAt"], after + month_ms)
        self.assertEqual(login.body["user"], user)
        login_token = login.body["token"]

        # /auth/me with valid and invalid credentials.
        me = self.api("GET", "/api/v1/auth/me", token=login_token)
        self.assertEqual(me.status, 200)
        self.assertEqual(me.body, {"ok": True, "user": user})

        for headers in [
            None,
            {"Authorization": "Basic abc"},
            {"Authorization": "Bearer "},
            {"Authorization": "Bearer not-a-real-token"},
            {"Authorization": "Bearer " + "x" * 80},
        ]:
            with self.subTest(headers=headers):
                r = self.api("GET", "/api/v1/auth/me", headers=headers)
                self.assert_error(r, 401, "unauthorized")

        # Logout only revokes the presented token.
        self.assert_error(self.api("POST", "/api/v1/auth/logout"), 401, "unauthorized")
        logout = self.api("POST", "/api/v1/auth/logout", token=login_token)
        self.assertEqual(logout.status, 200)
        self.assertEqual(logout.body, {"ok": True})
        self.assert_error(
            self.api("GET", "/api/v1/auth/me", token=login_token), 401, "unauthorized"
        )
        self.assert_error(
            self.api("POST", "/api/v1/auth/logout", token=login_token), 401, "unauthorized"
        )
        # The registration session is independent and still valid.
        self.assertEqual(self.api("GET", "/api/v1/auth/me", token=register_token).status, 200)
        self.assertEqual(
            self.api("POST", "/api/v1/auth/logout", token=register_token).body, {"ok": True}
        )
        self.assert_error(
            self.api("GET", "/api/v1/auth/me", token=register_token), 401, "unauthorized"
        )
        # A fresh login works again after logging out all sessions.
        relogin = self.login("user@example.com", "secret123")
        self.assertEqual(relogin.status, 200, relogin.body)
        self.assertEqual(
            self.api("GET", "/api/v1/auth/me", token=relogin.body["token"]).status, 200
        )

    def test_token_expiry_uses_unix_millis(self) -> None:
        clock = FakeClock()
        self.start_server(token_days=1, clock=clock)
        token, user = self.register_ok("expiry@example.com")
        self.assertEqual(user["createdAt"], clock.now)
        login = self.login("expiry@example.com", "secret123")
        self.assertEqual(login.status, 200, login.body)
        self.assertEqual(login.body["expiresAt"], clock.now + 86_400_000)
        self.assertEqual(self.api("GET", "/api/v1/auth/me", token=token).status, 200)

        clock.advance(86_400_000 - 1)
        self.assertEqual(self.api("GET", "/api/v1/auth/me", token=token).status, 200)
        clock.advance(1)
        self.assert_error(self.api("GET", "/api/v1/auth/me", token=token), 401, "unauthorized")
        # Expired sessions are pruned lazily; a fresh login works.
        fresh = self.login("expiry@example.com", "secret123")
        self.assertEqual(fresh.status, 200, fresh.body)
        self.assertEqual(
            self.api("GET", "/api/v1/auth/me", token=fresh.body["token"]).status, 200
        )
        with self.server.db.transaction(immediate=False) as conn:
            remaining = conn.execute("SELECT COUNT(*) AS n FROM sessions").fetchone()["n"]
        self.assertEqual(remaining, 1)

    def test_password_and_token_storage_security(self) -> None:
        # Use the shipped PBKDF2 iteration count and hash format here.
        self.start_server(pbkdf2_iterations=DEFAULT_PBKDF2_ITERATIONS)
        self.assertGreaterEqual(Config().pbkdf2_iterations, 210_000)
        self.assertEqual(DEFAULT_PBKDF2_ITERATIONS, 210_000)

        def register_known_code(email: str, password: str) -> tuple[str, str, dict[str, Any]]:
            code_resp = self.request_code(email, "register")
            self.assertEqual(code_resp.status, 200, code_resp.body)
            raw_code = code_resp.body["devCode"]
            reg = self.api(
                "POST",
                "/api/v1/auth/register",
                json_body={
                    "email": email,
                    "code": raw_code,
                    "password": password,
                    "nickname": "安全测试",
                },
            )
            self.assertEqual(reg.status, 201, reg.body)
            return raw_code, reg.body["token"], reg.body["user"]

        raw_code1, token1, user1 = register_known_code("sec1@example.com", "SamePassword1")
        raw_code2, token2, user2 = register_known_code("sec2@example.com", "SamePassword1")

        with self.server.db.transaction(immediate=False) as conn:
            u1 = conn.execute("SELECT * FROM users WHERE id = ?", (user1["id"],)).fetchone()
            u2 = conn.execute("SELECT * FROM users WHERE id = ?", (user2["id"],)).fetchone()
            sessions = conn.execute("SELECT * FROM sessions").fetchall()
            codes = conn.execute("SELECT * FROM email_codes").fetchall()
            user_cols = {r["name"] for r in conn.execute("PRAGMA table_info(users)")}
            session_cols = {r["name"] for r in conn.execute("PRAGMA table_info(sessions)")}
            code_cols = {r["name"] for r in conn.execute("PRAGMA table_info(email_codes)")}

        for row, password in [(u1, "SamePassword1"), (u2, "SamePassword1")]:
            stored = row["password_hash"]
            self.assertTrue(stored.startswith("pbkdf2_sha256$210000$"), stored[:40])
            scheme, iterations, salt_hex, digest_hex = stored.split("$")
            self.assertEqual(scheme, "pbkdf2_sha256")
            self.assertEqual(iterations, "210000")
            self.assertEqual(len(salt_hex), 32)  # 16 random bytes
            self.assertEqual(len(digest_hex), 64)  # SHA-256
            self.assertNotIn(password, stored)
            self.assertTrue(verify_password(password, stored))
            self.assertFalse(verify_password("wrong-password", stored))

        # Same password, different random salts -> different hashes.
        self.assertNotEqual(u1["password_hash"], u2["password_hash"])

        # Sessions store only SHA-256 of the token, never the raw token.
        self.assertEqual(len(sessions), 2)
        stored_hashes = {s["token_hash"] for s in sessions}
        for token in (token1, token2):
            self.assertIn(hashlib.sha256(token.encode()).hexdigest(), stored_hashes)
            self.assertNotIn(token, stored_hashes)
            self.assertNotIn(token, repr([tuple(s) for s in sessions]))

        # Password, token and code columns never store plaintext secrets.
        self.assertIn("password_hash", user_cols)
        self.assertNotIn("password", user_cols)
        self.assertIn("token_hash", session_cols)
        self.assertNotIn("token", session_cols)
        self.assertIn("code_hash", code_cols)
        self.assertNotIn("code", code_cols)

        # Verification codes store only a peppered HMAC, never the raw code.
        self.assertEqual(len(codes), 2)
        for row, raw_code in zip(sorted(codes, key=lambda r: r["email"]), (raw_code1, raw_code2)):
            self.assertRegex(row["code_hash"], re.compile(r"^[0-9a-f]{64}$"))
            self.assertNotEqual(row["code_hash"], raw_code)
        self.assertEqual({c["email"] for c in codes}, {"sec1@example.com", "sec2@example.com"})
        # HMAC binding differs by purpose/email/user even for the same code.
        h = self.server.hash_code
        self.assertNotEqual(
            h("register", "a@example.com", None, "123456"),
            h("register", "b@example.com", None, "123456"),
        )
        self.assertNotEqual(
            h("register", "a@example.com", None, "123456"),
            h("reset", "a@example.com", None, "123456"),
        )
        self.assertNotEqual(
            h("change_email", "a@example.com", "u_00000001", "123456"),
            h("change_email", "a@example.com", "u_00000002", "123456"),
        )

        # Token signatures/ids use the documented formats.
        self.assertRegex(user1["id"], USER_ID_RE)
        self.assertRegex(user2["id"], USER_ID_RE)
        self.assertNotEqual(user1["id"], user2["id"])
        self.assertEqual(hash_password("abc123").split("$")[1], "210000")
        self.assertEqual(hash_password("abc123", 210_000).split("$")[1], "210000")

    def test_profile_update(self) -> None:
        token, user = self.register_ok("profile@example.com", nickname="旧昵称")
        created_at = user["createdAt"]

        # Empty / unknown-only PATCH is a no-op returning the current user.
        for body in [{}, {"unknown": "ignored"}]:
            r = self.api("PATCH", ACCOUNT_PATHS, json_body=body, token=token)
            self.assertEqual(r.status, 200, r.body)
            self.assertEqual(set(r.body.keys()), {"ok", "user"})
            self.assertEqual(r.body["user"]["nickname"], "旧昵称")
            self.assertEqual(r.body["user"]["signature"], "")
            self.assertEqual(r.body["user"]["updatedAt"], created_at)

        # Update nickname only (trimmed).
        r = self.api("PATCH", ACCOUNT_PATHS, json_body={"nickname": "  新昵称  "}, token=token)
        self.assertEqual(r.status, 200, r.body)
        self.assert_user_shape(r.body["user"])
        self.assertEqual(r.body["user"]["nickname"], "新昵称")
        self.assertEqual(r.body["user"]["signature"], "")
        self.assertEqual(r.body["user"]["email"], "profile@example.com")
        self.assertGreaterEqual(r.body["user"]["updatedAt"], created_at)
        first_updated = r.body["user"]["updatedAt"]

        # Update signature only; value is preserved verbatim.
        signature = "  今天也要好好睡觉 🌙  "
        r = self.api("PATCH", ACCOUNT_PATHS, json_body={"signature": signature}, token=token)
        self.assertEqual(r.status, 200, r.body)
        self.assertEqual(r.body["user"]["nickname"], "新昵称")
        self.assertEqual(r.body["user"]["signature"], signature)
        self.assertGreaterEqual(r.body["user"]["updatedAt"], first_updated)
        second_updated = r.body["user"]["updatedAt"]

        # Update both.
        r = self.api(
            "PATCH",
            ACCOUNT_PATHS,
            json_body={"nickname": " 再改一次 ", "signature": "x" * 100, "extra": 1},
            token=token,
        )
        self.assertEqual(r.status, 200, r.body)
        self.assertEqual(r.body["user"]["nickname"], "再改一次")
        self.assertEqual(r.body["user"]["signature"], "x" * 100)
        self.assertGreaterEqual(r.body["user"]["updatedAt"], second_updated)

        # POST /account is the Android-friendly alias for PATCH /account (same behavior).
        r = self.api("POST", ACCOUNT_PATHS, json_body={"nickname": "经 POST 更新"}, token=token)
        self.assertEqual(r.status, 200, r.body)
        self.assertEqual(r.body["user"]["nickname"], "经 POST 更新")
        self.assertEqual(r.body["user"]["signature"], "x" * 100)
        r = self.api("PATCH", ACCOUNT_PATHS, json_body={"nickname": "再改一次"}, token=token)
        self.assertEqual(r.status, 200, r.body)

        # Validation failures leave the user untouched.
        invalid_bodies = [
            ({"nickname": ""}, "invalid_nickname"),
            ({"nickname": "   "}, "invalid_nickname"),
            ({"nickname": "x" * 31}, "invalid_nickname"),
            ({"nickname": None}, "invalid_nickname"),
            ({"nickname": 123}, "invalid_nickname"),
            ({"signature": "x" * 101}, "invalid_signature"),
            ({"signature": None}, "invalid_signature"),
            ({"nickname": "合法", "signature": 42}, "invalid_signature"),
        ]
        for body, expected_code in invalid_bodies:
            with self.subTest(body=body):
                r = self.api("PATCH", ACCOUNT_PATHS, json_body=body, token=token)
                self.assert_error(r, 400, expected_code)
        me = self.api("GET", "/api/v1/auth/me", token=token)
        self.assertEqual(me.body["user"]["nickname"], "再改一次")
        self.assertEqual(me.body["user"]["signature"], "x" * 100)

        # Auth and JSON errors.
        self.assert_error(self.api("PATCH", ACCOUNT_PATHS, json_body={"nickname": "x"}), 401, "unauthorized")
        self.assert_error(
            self.api("PATCH", ACCOUNT_PATHS, raw_body="{not json", token=token),
            400,
            "invalid_json",
        )
        self.assert_error(
            self.api("PATCH", ACCOUNT_PATHS, json_body=["nickname"], token=token),
            400,
            "invalid_json",
        )

    def test_change_password_revokes_other_sessions(self) -> None:
        token_a, user = self.register_ok("pw@example.com", password="secret123")
        login_b = self.login("pw@example.com", "secret123")
        login_c = self.login("pw@example.com", "secret123")
        token_b = login_b.body["token"]
        token_c = login_c.body["token"]

        with self.server.db.transaction(immediate=False) as conn:
            old_hash = conn.execute(
                "SELECT password_hash FROM users WHERE id = ?", (user["id"],)
            ).fetchone()["password_hash"]

        # Wrong current password -> 400 code=wrong_password, nothing revoked.
        r = self.api(
            "POST",
            "/api/v1/account/password",
            json_body={"currentPassword": "wrong-password", "newPassword": "newsecret456"},
            token=token_a,
        )
        self.assert_error(r, 400, "wrong_password", "当前密码不正确")
        r = self.api(
            "POST",
            "/api/v1/account/password",
            json_body={"newPassword": "newsecret456"},
            token=token_a,
        )
        self.assert_error(r, 400, "wrong_password", "当前密码不正确")
        self.assertEqual(self.api("GET", "/api/v1/auth/me", token=token_b).status, 200)

        # Invalid new password -> 400 invalid_password, password unchanged.
        r = self.api(
            "POST",
            "/api/v1/account/password",
            json_body={"currentPassword": "secret123", "newPassword": "12345"},
            token=token_a,
        )
        self.assert_error(r, 400, "invalid_password")
        self.assertEqual(self.login("pw@example.com", "secret123").status, 200)

        # Unauthenticated.
        r = self.api(
            "POST",
            "/api/v1/account/password",
            json_body={"currentPassword": "secret123", "newPassword": "newsecret456"},
        )
        self.assert_error(r, 401, "unauthorized")

        # Success: current token stays valid, every other session is revoked.
        r = self.api(
            "POST",
            "/api/v1/account/password",
            json_body={"currentPassword": "secret123", "newPassword": "newsecret456"},
            token=token_a,
        )
        self.assertEqual(r.status, 200, r.body)
        self.assertEqual(r.body, {"ok": True})
        self.assertEqual(self.api("GET", "/api/v1/auth/me", token=token_a).status, 200)
        self.assert_error(self.api("GET", "/api/v1/auth/me", token=token_b), 401, "unauthorized")
        self.assert_error(self.api("GET", "/api/v1/auth/me", token=token_c), 401, "unauthorized")

        # Old password no longer works; new password does.
        self.assert_error(
            self.login("pw@example.com", "secret123"), 401, "invalid_credentials", "邮箱或密码不正确"
        )
        new_login = self.login("pw@example.com", "newsecret456")
        self.assertEqual(new_login.status, 200, new_login.body)
        self.assertEqual(
            self.api("GET", "/api/v1/auth/me", token=new_login.body["token"]).status, 200
        )

        with self.server.db.transaction(immediate=False) as conn:
            row = conn.execute(
                "SELECT password_hash, updated_at FROM users WHERE id = ?", (user["id"],)
            ).fetchone()
        self.assertNotEqual(row["password_hash"], old_hash)
        self.assertNotIn("newsecret456", row["password_hash"])
        self.assertGreaterEqual(row["updated_at"], user["updatedAt"])

    def test_change_email_flow(self) -> None:
        token_a, user_a = self.register_ok("old@example.com", nickname="换邮箱用户")
        token_b, _ = self.register_ok("b@example.com")

        def confirm(token: str | None, new_email: Any, code: Any) -> ApiResponse:
            return self.api(
                "POST",
                "/api/v1/account/email",
                json_body={"newEmail": new_email, "code": code},
                token=token,
            )

        # Auth / validation.
        self.assert_error(confirm(None, "new@example.com", "123456"), 401, "unauthorized")
        self.assert_error(
            self.request_code("new@example.com", "change_email"), 401, "unauthorized"
        )
        code_resp = self.request_code("new@example.com", "change_email", token=token_a)
        self.assertEqual(code_resp.status, 200, code_resp.body)
        code_new = code_resp.body["devCode"]
        self.assert_error(confirm(token_a, "not-an-email", code_new), 400, "invalid_email")
        self.assert_error(confirm(token_a, "new@example.com", "abc"), 400, "invalid_code")
        self.assert_error(confirm(token_a, "new@example.com", None), 400, "invalid_code")

        # Wrong code increments attempts but does not consume the code.
        self.assert_error(confirm(token_a, "new@example.com", _other_code(code_new)), 400, "invalid_code")

        # The code is bound to user A: user B cannot use it, and B's attempt
        # must not burn A's attempts.
        self.assert_error(confirm(token_b, "new@example.com", code_new), 400, "invalid_code")
        with self.server.db.transaction(immediate=False) as conn:
            row = conn.execute(
                "SELECT user_id, attempts, used FROM email_codes "
                "WHERE email = 'new@example.com' AND purpose = 'change_email'"
            ).fetchone()
        self.assertEqual(row["user_id"], user_a["id"])
        self.assertEqual((row["attempts"], row["used"]), (1, 0))

        # Code requested for another address cannot confirm a different address.
        code_other_resp = self.request_code("another@example.com", "change_email", token=token_a)
        self.assertEqual(code_other_resp.status, 200, code_other_resp.body)
        self.assert_error(confirm(token_a, "other@example.com", code_other_resp.body["devCode"]), 400, "invalid_code")

        # Conflict check: new email already registered -> 409.
        self.assert_error(confirm(token_a, "b@example.com", code_new), 409, "email_registered", "该邮箱已被注册")
        self.assert_error(confirm(token_a, "B@Example.com", "000000"), 409, "email_registered", "该邮箱已被注册")

        # Success (normalized input; A's earlier wrong attempt still allowed).
        before = int(time.time() * 1000)
        success = confirm(token_a, "  NEW@Example.com ", code_new)
        self.assertEqual(success.status, 200, success.body)
        self.assertEqual(set(success.body.keys()), {"ok", "user"})
        new_user = success.body["user"]
        self.assert_user_shape(new_user)
        self.assertEqual(new_user["id"], user_a["id"])
        self.assertEqual(new_user["email"], "new@example.com")
        self.assertEqual(new_user["nickname"], "换邮箱用户")
        self.assertIs(new_user["emailVerified"], True)
        self.assertGreaterEqual(new_user["updatedAt"], max(user_a["updatedAt"], before))

        # Session still valid and reflects new email; old email no longer logs in.
        me = self.api("GET", "/api/v1/auth/me", token=token_a)
        self.assertEqual(me.status, 200)
        self.assertEqual(me.body["user"]["email"], "new@example.com")
        self.assert_error(self.login("old@example.com", "secret123"), 401, "invalid_credentials", "邮箱或密码不正确")
        self.assertEqual(self.login("new@example.com", "secret123").status, 200)

        # Replaying the consumed code: the address now exists -> 409.
        self.assert_error(confirm(token_a, "new@example.com", code_new), 409, "email_registered")

        # A different user B can now claim A's freed old address.
        self.assertEqual(self.request_code("old@example.com", "change_email", token=token_b).status, 200)

        # Race-style conflict: code requested while free, email registered by
        # someone else before confirmation -> 409.
        late_code = self.request_code("late@example.com", "change_email", token=token_a).body["devCode"]
        self.register_ok("late@example.com")
        self.assert_error(confirm(token_a, "late@example.com", late_code), 409, "email_registered")

    def test_password_reset_flow(self) -> None:
        token_a, user_a = self.register_ok("reset-a@example.com", password="secret123")
        token_a2 = self.login("reset-a@example.com", "secret123").body["token"]
        token_b, user_b = self.register_ok("reset-b@example.com", password="secret123")

        def reset(email: Any, code: Any, new_password: Any) -> ApiResponse:
            return self.api(
                "POST",
                "/api/v1/auth/password/reset",
                json_body={"email": email, "code": code, "newPassword": new_password},
            )

        # Code request rules.
        self.assert_error(self.request_code("ghost@example.com", "reset"), 404, "email_not_registered", "该邮箱尚未注册")
        code_a = self.request_code("reset-a@example.com", "reset").body["devCode"]
        code_b_resp = self.request_code("reset-b@example.com", "reset")
        code_b = code_b_resp.body["devCode"]

        self.assert_error(reset("ghost@example.com", "123456", "newsecret456"), 400, "invalid_code")
        self.assert_error(reset("bad-email", code_a, "newsecret456"), 400, "invalid_email")
        self.assert_error(reset("reset-a@example.com", code_a, "12345"), 400, "invalid_password")
        self.assert_error(reset("reset-a@example.com", "abc", "newsecret456"), 400, "invalid_code")
        # B's code cannot reset A's password.
        self.assert_error(reset("reset-a@example.com", code_b, "newsecret456"), 400, "invalid_code")
        # Wrong code for A.
        self.assert_error(reset("reset-a@example.com", _other_code(code_a), "newsecret456"), 400, "invalid_code")

        # Short-password failure above did not consume code A, so it still works.
        before = int(time.time() * 1000)
        success = reset("  RESET-A@Example.com ", code_a, "newsecret456")
        self.assertEqual(success.status, 200, success.body)
        self.assertEqual(success.body, {"ok": True})

        # All of A's sessions are revoked; B's session is unaffected.
        self.assert_error(self.api("GET", "/api/v1/auth/me", token=token_a), 401, "unauthorized")
        self.assert_error(self.api("GET", "/api/v1/auth/me", token=token_a2), 401, "unauthorized")
        self.assertEqual(self.api("GET", "/api/v1/auth/me", token=token_b).status, 200)

        # Old password fails, new password works.
        self.assert_error(self.login("reset-a@example.com", "secret123"), 401, "invalid_credentials", "邮箱或密码不正确")
        new_login = self.login("reset-a@example.com", "newsecret456")
        self.assertEqual(new_login.status, 200, new_login.body)

        # Code A is single-use.
        self.assert_error(reset("reset-a@example.com", code_a, "anotherpass789"), 400, "invalid_code")
        self.assertEqual(self.login("reset-a@example.com", "newsecret456").status, 200)

        # B's reset code was not touched by A's flow and still resets B.
        b_success = reset("reset-b@example.com", code_b, "bnewsecret")
        self.assertEqual(b_success.status, 200, b_success.body)
        self.assert_error(self.api("GET", "/api/v1/auth/me", token=token_b), 401, "unauthorized")
        self.assertEqual(self.login("reset-b@example.com", "bnewsecret").status, 200)

        with self.server.db.transaction(immediate=False) as conn:
            row = conn.execute(
                "SELECT used FROM email_codes WHERE email = 'reset-a@example.com' AND purpose = 'reset'"
            ).fetchone()
            user_row = conn.execute(
                "SELECT password_hash, updated_at FROM users WHERE id = ?", (user_a["id"],)
            ).fetchone()
        self.assertEqual(row["used"], 1)
        self.assertNotIn("newsecret456", user_row["password_hash"])
        self.assertGreaterEqual(user_row["updated_at"], max(user_a["updatedAt"], before))
        self.assertNotEqual(user_b["id"], user_a["id"])

    def test_delete_account_flow(self) -> None:
        token_a, user_a = self.register_ok("delete-a@example.com", password="secret123")
        token_a2 = self.login("delete-a@example.com", "secret123").body["token"]
        token_b, user_b = self.register_ok("keep-b@example.com", password="secret123")

        # Give both users sync data so cascade deletion can be verified.
        doc_a = {"version": 1, "books": {"a": {"title": "A"}}, "bookmarks": [], "history": [], "prefs": {}}
        doc_b = {"version": 1, "books": {"b": {"title": "B"}}, "bookmarks": [], "history": [], "prefs": {}}
        self.assertEqual(self.api("PUT", "/api/v1/sync", json_body=doc_a, token=token_a).status, 200)
        self.assertEqual(self.api("PUT", "/api/v1/sync", json_body=doc_b, token=token_b).status, 200)

        def delete(token: str | None, password: Any, code: Any) -> ApiResponse:
            return self.api(
                "DELETE",
                ACCOUNT_PATHS,
                json_body={"password": password, "code": code},
                token=token,
            )

        # Auth and email-code rules.
        self.assert_error(delete(None, "secret123", "123456"), 401, "unauthorized")
        self.assert_error(self.request_code("delete-a@example.com", "delete"), 401, "unauthorized")
        self.assert_error(
            self.request_code("keep-b@example.com", "delete", token=token_a),
            400,
            "email_mismatch",
        )
        code_resp = self.request_code("  DELETE-A@example.com ", "delete", token=token_a)
        self.assertEqual(code_resp.status, 200, code_resp.body)
        code = code_resp.body["devCode"]
        with self.server.db.transaction(immediate=False) as conn:
            row = conn.execute(
                "SELECT email, user_id, purpose FROM email_codes WHERE purpose = 'delete'"
            ).fetchone()
        self.assertEqual(row["email"], "delete-a@example.com")
        self.assertEqual(row["user_id"], user_a["id"])

        # Wrong password -> 400 wrong_password; the code is not consumed.
        self.assert_error(delete(token_a, "wrong-password", code), 400, "wrong_password", "当前密码不正确")
        # Wrong code -> 400 invalid_code.
        self.assert_error(delete(token_a, "secret123", _other_code(code)), 400, "invalid_code")

        # Correct password + code succeeds (via the second session of the same user).
        success = delete(token_a2, "secret123", code)
        self.assertEqual(success.status, 200, success.body)
        self.assertEqual(success.body, {"ok": True})

        # All tokens invalid, login impossible.
        for token in (token_a, token_a2):
            self.assert_error(self.api("GET", "/api/v1/auth/me", token=token), 401, "unauthorized")
        self.assert_error(self.login("delete-a@example.com", "secret123"), 401, "invalid_credentials", "邮箱或密码不正确")

        # User, sessions, codes and sync data are gone; other user untouched.
        with self.server.db.transaction(immediate=False) as conn:
            self.assertIsNone(conn.execute("SELECT 1 FROM users WHERE id = ?", (user_a["id"],)).fetchone())
            self.assertEqual(conn.execute("SELECT COUNT(*) AS n FROM sessions WHERE user_id = ?", (user_a["id"],)).fetchone()["n"], 0)
            self.assertEqual(conn.execute("SELECT COUNT(*) AS n FROM email_codes WHERE email = 'delete-a@example.com' OR user_id = ?", (user_a["id"],)).fetchone()["n"], 0)
            self.assertEqual(conn.execute("SELECT COUNT(*) AS n FROM sync_docs WHERE user_id = ?", (user_a["id"],)).fetchone()["n"], 0)
        self.assertEqual(self.api("GET", "/api/v1/auth/me", token=token_b).body["user"]["id"], user_b["id"])
        sync_b = self.api("GET", "/api/v1/sync", token=token_b)
        self.assertEqual(sync_b.status, 200)
        self.assertEqual(sync_b.body["data"], doc_b)

        # The email is free again: re-registering creates a fresh account with
        # no access to the deleted user's old sync data.
        token_new, user_new = self.register_ok("delete-a@example.com", password="newpass123")
        self.assertNotEqual(user_new["id"], user_a["id"])
        self.assertEqual(self.api("GET", "/api/v1/sync", token=token_new).body, {"ok": True, "data": None, "updatedAt": 0})
        self.assert_error(self.api("GET", "/api/v1/auth/me", token=token_a), 401, "unauthorized")


# ---------------------------------------------------------------------------
# Cloud sync
# ---------------------------------------------------------------------------


class SyncTests(ServerTestCase):
    SAMPLE_DOC: dict[str, Any] = {
        "version": 1,
        "exportedAt": 1767225600000,
        "account": {"email": "sync-a@example.com", "nickname": "听雨的人"},
        "books": {
            "book-1": {
                "title": "三体",
                "author": "刘慈欣",
                "chapters": 3,
                "tags": ["科幻", "中文"],
                "meta": {"cached": True, "score": 9.5, "extra": None},
            }
        },
        "bookmarks": [{"book": "book-1", "chapter": 2, "offset": 128, "note": "🌙 好句"}],
        "history": [{"book": "book-1", "chapter": 1, "at": 1767225500000}],
        "prefs": {"fontSize": 18, "lineHeight": 1.8, "theme": "dark", "autoCache": True},
    }

    def test_sync_roundtrip_isolation_and_errors(self) -> None:
        clock = FakeClock()
        self.start_server(clock=clock)
        token_a, _ = self.register_ok("sync-a@example.com")
        token_b, _ = self.register_ok("sync-b@example.com")

        # Auth required; empty state for a fresh account.
        self.assert_error(self.api("GET", "/api/v1/sync"), 401, "unauthorized")
        self.assert_error(self.api("GET", "/api/v1/sync", token="bogus"), 401, "unauthorized")
        self.assert_error(self.api("PUT", "/api/v1/sync", json_body=self.SAMPLE_DOC), 401, "unauthorized")
        empty = self.api("GET", "/api/v1/sync", token=token_a)
        self.assertEqual(empty.status, 200)
        self.assertEqual(empty.body, {"ok": True, "data": None, "updatedAt": 0})
        self.assertEqual(set(empty.body.keys()), {"ok", "data", "updatedAt"})

        # First PUT.
        clock.advance(1_000)
        put1 = self.api("PUT", "/api/v1/sync", json_body=self.SAMPLE_DOC, token=token_a)
        self.assertEqual(put1.status, 200, put1.body)
        self.assertEqual(set(put1.body.keys()), {"ok", "updatedAt"})
        self.assertIs(put1.body["ok"], True)
        self.assertEqual(put1.body["updatedAt"], clock.now)

        get1 = self.api("GET", "/api/v1/sync", token=token_a)
        self.assertEqual(get1.status, 200)
        self.assertEqual(set(get1.body.keys()), {"ok", "data", "updatedAt"})
        self.assertEqual(get1.body["data"], self.SAMPLE_DOC)
        self.assertEqual(get1.body["updatedAt"], put1.body["updatedAt"])

        # Second PUT replaces the document and advances updatedAt.
        clock.advance(5_000)
        doc2 = {
            "version": 2,
            "exportedAt": 1767225700000,
            "books": {},
            "bookmarks": [1, 2, 3],
            "history": [],
            "prefs": {"theme": "light"},
            "extraKey": {"nested": [True, False, None, 0, ""]},
        }
        put2 = self.api("PUT", "/api/v1/sync", json_body=doc2, token=token_a)
        self.assertEqual(put2.status, 200, put2.body)
        self.assertEqual(put2.body["updatedAt"], clock.now)
        self.assertGreater(put2.body["updatedAt"], put1.body["updatedAt"])
        get2 = self.api("GET", "/api/v1/sync", token=token_a)
        self.assertEqual(get2.body["data"], doc2)
        self.assertEqual(get2.body["updatedAt"], put2.body["updatedAt"])

        # Isolation: B sees nothing until B writes; A's doc is untouched.
        self.assertEqual(self.api("GET", "/api/v1/sync", token=token_b).body, {"ok": True, "data": None, "updatedAt": 0})
        doc_b = {"version": 1, "exportedAt": 1, "books": {"b": {}}, "bookmarks": [], "history": [], "prefs": {}}
        self.assertEqual(self.api("PUT", "/api/v1/sync", json_body=doc_b, token=token_b).status, 200)
        self.assertEqual(self.api("GET", "/api/v1/sync", token=token_b).body["data"], doc_b)
        self.assertEqual(self.api("GET", "/api/v1/sync", token=token_a).body["data"], doc2)

        # Invalid JSON bodies / non-object JSON -> 400 and data unchanged.
        bad_bodies: list[Any] = [
            b"",
            b"{bad json",
            b"[]",
            b"[1,2,3]",
            b'"just a string"',
            b"123",
            b"null",
            b"true",
            b'{"a": NaN}',
            b'{"a": Infinity}',
            b'{"a":1} trailing',
            b"\xff\xfe{}",
            b'{"a": 1e999}',
        ]
        for raw in bad_bodies:
            with self.subTest(raw=raw[:30]):
                r = self.api("PUT", "/api/v1/sync", raw_body=raw, token=token_a)
                self.assert_error(r, 400, "invalid_json")
        self.assertEqual(self.api("GET", "/api/v1/sync", token=token_a).body["data"], doc2)

        # Unknown but valid JSON keys/values are stored verbatim (object body).
        extra_doc = {"version": 1, "unicode": "中文🌙", "nested": {"list": [1, 2.5, None, False]}}
        clock.advance(1_000)
        put3 = self.api("PUT", "/api/v1/sync", json_body=extra_doc, token=token_a)
        self.assertEqual(put3.status, 200, put3.body)
        self.assertEqual(self.api("GET", "/api/v1/sync", token=token_a).body["data"], extra_doc)

        # Exactly 2 MiB is accepted; 2 MiB + 1 is rejected with 413.
        prefix = b'{"version":1,"blob":"'
        suffix = b'"}'
        blob_len = SYNC_BODY_LIMIT - len(prefix) - len(suffix)
        exact_body = prefix + (b"a" * blob_len) + suffix
        self.assertEqual(len(exact_body), SYNC_BODY_LIMIT)
        clock.advance(1_000)
        exact_put = self.api("PUT", "/api/v1/sync", raw_body=exact_body, token=token_a)
        self.assertEqual(exact_put.status, 200, exact_put.raw[:300])
        self.assertEqual(exact_put.body["updatedAt"], clock.now)
        exact_get = self.api("GET", "/api/v1/sync", token=token_a)
        self.assertEqual(exact_get.status, 200)
        self.assertEqual(exact_get.body["updatedAt"], clock.now)
        self.assertEqual(exact_get.body["data"]["version"], 1)
        self.assertEqual(len(exact_get.body["data"]["blob"]), blob_len)

        too_big = prefix + (b"a" * (blob_len + 1)) + suffix
        self.assertEqual(len(too_big), SYNC_BODY_LIMIT + 1)
        rejected = self.api("PUT", "/api/v1/sync", raw_body=too_big, token=token_a)
        self.assert_error(rejected, 413, "payload_too_large")
        self.assertIn("2 MiB", rejected.body["error"])
        # Previous document (exact limit) is still intact.
        after_reject = self.api("GET", "/api/v1/sync", token=token_a)
        self.assertEqual(after_reject.status, 200)
        self.assertEqual(after_reject.body["updatedAt"], clock.now)
        self.assertEqual(len(after_reject.body["data"]["blob"]), blob_len)


# ---------------------------------------------------------------------------
# Mailers, HTTP edge cases, concurrency, config, CLI
# ---------------------------------------------------------------------------


class MailerAndHttpEdgeTests(ServerTestCase):
    def test_smtp_mailer_success_failure_and_devcode_hidden(self) -> None:
        # 1) SMTP configured (injected recording mailer), production mode.
        recorder = RecordingMailer()
        self.start_server(mailer=recorder, dev_mode=False, smtp_host="smtp.example.test")
        health = self.api("GET", "/api/v1/health")
        self.assertEqual(health.body, {"ok": True, "service": "nomi-account", "mailConfigured": True, "devMode": False})
        r = self.request_code("smtp@example.com", "register")
        self.assertEqual(r.status, 200, r.body)
        self.assertEqual(set(r.body.keys()), {"ok", "expiresIn"})
        self.assertEqual(r.body["expiresIn"], 600)
        self.assertEqual(len(recorder.sent), 1)
        sent = recorder.sent[0]
        self.assertEqual(sent["to"], "smtp@example.com")
        self.assertEqual(sent["purpose"], "register")
        self.assertEqual(sent["ttl"], 600)
        self.assertRegex(sent["code"], CODE_RE)
        registered = self.api(
            "POST",
            "/api/v1/auth/register",
            json_body={
                "email": "smtp@example.com",
                "code": sent["code"],
                "password": "secret123",
                "nickname": "SMTP 用户",
            },
        )
        self.assertEqual(registered.status, 201, registered.body)

        # 2) Dev mode + SMTP configured still uses SMTP and hides devCode.
        recorder_dev = RecordingMailer()
        self.start_server(mailer=recorder_dev, dev_mode=True, smtp_host="smtp.example.test")
        health_dev = self.api("GET", "/api/v1/health")
        self.assertEqual(health_dev.body, {"ok": True, "service": "nomi-account", "mailConfigured": True, "devMode": True})
        r = self.request_code("devsmtp@example.com", "register")
        self.assertEqual(r.status, 200, r.body)
        self.assertEqual(set(r.body.keys()), {"ok", "expiresIn"})
        self.assertEqual(len(recorder_dev.sent), 1)
        self.assertRegex(recorder_dev.sent[0]["code"], CODE_RE)

        # 3) SMTP send failure -> 502, no code row left, no cooldown burned.
        clock = FakeClock()
        failing = FailingMailer()
        self.start_server(
            mailer=failing,
            dev_mode=False,
            smtp_host="smtp.example.test",
            code_cooldown_seconds=60,
            clock=clock,
        )
        failed = self.request_code("fail@example.com", "register")
        self.assert_error(failed, 502, "mail_send_failed", "验证码邮件发送失败，请稍后重试")
        self.assertNotIn("smtp down", failed.raw.decode("utf-8"))
        self.assertNotIn("测试细节", failed.raw.decode("utf-8"))
        self.assertEqual(failing.calls, 1)
        with self.server.db.transaction(immediate=False) as conn:
            count = conn.execute("SELECT COUNT(*) AS n FROM email_codes").fetchone()["n"]
        self.assertEqual(count, 0)

        # A failed send leaves no cooldown row: immediate retry reaches SMTP again.
        failed_again = self.request_code("fail@example.com", "register")
        self.assert_error(failed_again, 502, "mail_send_failed")
        self.assertEqual(failing.calls, 2)

        # Recovery: once mail works, the same request succeeds (no stale 429).
        recovered = RecordingMailer()
        self.server.mailer = recovered
        ok = self.request_code("fail@example.com", "register")
        self.assertEqual(ok.status, 200, ok.body)
        self.assertEqual(set(ok.body.keys()), {"ok", "expiresIn"})
        self.assertEqual(len(recovered.sent), 1)
        # Now that a real code exists, the 60s cooldown applies.
        cooled = self.request_code("fail@example.com", "register")
        self.assert_error(cooled, 429, "rate_limited")
        with self.server.db.transaction(immediate=False) as conn:
            rows = conn.execute("SELECT active, used, attempts FROM email_codes").fetchall()
        self.assertEqual(len(rows), 1)
        self.assertEqual((rows[0]["active"], rows[0]["used"], rows[0]["attempts"]), (1, 0, 0))

        # 4) Real SmtpMailer builds a proper message without needing a network.
        config = Config(smtp_host="smtp.example.test", smtp_port=465, smtp_user="u@example.test", smtp_pass="pw", smtp_from="Nomi <noreply@example.test>")
        smtp_mailer = nomi_server.SmtpMailer(config)
        msg = smtp_mailer._build_message("user@example.com", "reset", "123456", 600)
        self.assertEqual(msg["To"], "user@example.com")
        self.assertIn("123456", msg.get_content())
        self.assertIn("10 分钟", msg.get_content())
        self.assertTrue(smtp_mailer.use_ssl)
        self.assertFalse(smtp_mailer.use_starttls)
        plain_config = Config(smtp_host="smtp.example.test", smtp_port=587, smtp_ssl=False, smtp_starttls=True)
        plain_mailer = nomi_server.SmtpMailer(plain_config)
        self.assertFalse(plain_mailer.use_ssl)
        self.assertTrue(plain_mailer.use_starttls)
        # Unreachable SMTP server surfaces as MailerError (connection refused).
        with socket.socket() as probe:
            probe.bind(("127.0.0.1", 0))
            dead_port = probe.getsockname()[1]
        dead_mailer = nomi_server.SmtpMailer(Config(smtp_host="127.0.0.1", smtp_port=dead_port, smtp_ssl=False, smtp_user="", smtp_pass=""))
        original_timeout = dead_mailer.timeout
        dead_mailer.timeout = 1.0
        try:
            with self.assertRaises(nomi_server.MailerError):
                dead_mailer.send_code("user@example.com", "register", "123456", 600)
        finally:
            dead_mailer.timeout = original_timeout

    def test_real_smtp_mailer_plain_smtp_delivery(self) -> None:
        fake = FakeSmtpServer()
        fake_thread = threading.Thread(target=fake.serve_forever, kwargs={"poll_interval": 0.02}, daemon=True)
        fake_thread.start()
        self.addCleanup(fake_thread.join, 10)
        self.addCleanup(fake.server_close)
        self.addCleanup(fake.shutdown)

        # No injected mailer: NomiServer builds a real SmtpMailer from config.
        self.start_server(
            dev_mode=False,
            smtp_host="127.0.0.1",
            smtp_port=fake.server_address[1],
            smtp_ssl=False,
            smtp_starttls=False,
            smtp_user="",
            smtp_pass="",
            smtp_from="Nomi <noreply@example.test>",
        )
        health = self.api("GET", "/api/v1/health")
        self.assertEqual(health.body["mailConfigured"], True)
        self.assertEqual(health.body["devMode"], False)

        response = self.request_code("smtp-live@example.com", "register")
        self.assertEqual(response.status, 200, response.body)
        self.assertEqual(set(response.body.keys()), {"ok", "expiresIn"})
        self.assertEqual(len(fake.messages), 1)

        parsed = email.parser.BytesParser(policy=email.policy.default).parsebytes(fake.messages[0])
        self.assertEqual(parsed["To"], "smtp-live@example.com")
        self.assertEqual(parsed["From"], "Nomi <noreply@example.test>")
        self.assertIn("诺眠", str(parsed["Subject"]))
        body_text = parsed.get_content()
        self.assertIn("注册诺眠账号", body_text)
        match = re.search(r"\b([0-9]{6})\b", body_text)
        self.assertIsNotNone(match, body_text)
        assert match is not None
        code = match.group(1)

        registered = self.api(
            "POST",
            "/api/v1/auth/register",
            json_body={
                "email": "smtp-live@example.com",
                "code": code,
                "password": "secret123",
                "nickname": "真实 SMTP 用户",
            },
        )
        self.assertEqual(registered.status, 201, registered.body)
        self.assertEqual(registered.body["user"]["email"], "smtp-live@example.com")

    def test_http_error_shapes(self) -> None:
        # Landing page -> 200 HTML with strict CSP (no scripts allowed).
        landing = http_request(self.harness.base_url, "GET", "/")
        self.assertEqual(landing.status, 200)
        self.assertIn("text/html", landing.headers.get("content-type", ""))
        self.assertIn("诺眠 Nomi", landing.raw.decode("utf-8"))
        self.assertIn('<link rel="icon" type="image/png" href="/icon.png">', landing.raw.decode("utf-8"))
        self.assertNotIn("script-src", landing.headers.get("content-security-policy", ""))

        # Favicon / launcher icon is the real app icon and is served as PNG.
        icon = http_request(self.harness.base_url, "GET", "/icon.png")
        self.assertEqual(icon.status, 200)
        self.assertEqual(icon.headers.get("content-type", ""), "image/png")
        self.assertTrue(icon.raw.startswith(b"\x89PNG\r\n\x1a\n"))
        self.assertGreater(len(icon.raw), 1000)

        # Unknown routes -> 404 JSON.
        for method, path in [("GET", "/api/v1/unknown"), ("POST", "/"), ("GET", "/api/v1/health/"), ("POST", "/api/v1/nope")]:
            with self.subTest(method=method, path=path):
                r = self.api(method, path)
                self.assert_error(r, 404, "not_found")

        # Method not allowed -> 405 JSON with Allow header.
        cases = [
            ("POST", "/api/v1/health", {"GET"}),
            ("GET", "/api/v1/auth/login", {"POST"}),
            ("PUT", "/api/v1/auth/register", {"POST"}),
            ("DELETE", "/api/v1/sync", {"GET", "PUT"}),
            ("GET", "/api/v1/account", {"POST", "PATCH", "DELETE"}),
            ("OPTIONS", "/api/v1/health", {"GET"}),
        ]
        for method, path, expected in cases:
            with self.subTest(method=method, path=path):
                r = self.api(method, path, json_body={"x": 1} if method in ("POST", "PUT", "PATCH") else _UNSET)
                self.assert_error(r, 405, "method_not_allowed")
                allow = {m.strip() for m in r.headers.get("allow", "").split(",") if m.strip()}
                self.assertEqual(allow, expected)
                self.assertEqual(r.headers.get("connection", "").lower(), "close")

        # Malformed / non-object JSON -> 400 JSON.
        malformed = [b"", b"   ", b"{bad", b"[]", b"null", b"123", b'"str"', b'{"email": NaN}', b'{"a":1}{"b":2}', b"\xff\xfe"]
        for raw in malformed:
            with self.subTest(raw=raw):
                r = self.api("POST", "/api/v1/auth/register", raw_body=raw)
                self.assert_error(r, 400, "invalid_json")

        # Oversized general JSON body -> 413 JSON.
        big = json.dumps({"email": "a@example.com", "password": "x" * (70 * 1024)}).encode()
        r = self.api("POST", "/api/v1/auth/login", raw_body=big)
        self.assert_error(r, 413, "payload_too_large")

        # 400 / 401 / 409 shapes.
        self.assert_error(self.request_code("bad", "register"), 400, "invalid_email")
        self.assert_error(self.api("GET", "/api/v1/auth/me"), 401, "unauthorized")
        self.register_ok("exists@example.com")
        self.assert_error(self.request_code("exists@example.com", "register"), 409, "email_registered", "该邮箱已注册，请直接登录")

        # Unexpected internal error -> generic 500 JSON (no traceback/details).
        with mock.patch.object(
            nomi_server.NomiRequestHandler,
            "_handle_health",
            side_effect=RuntimeError("secret-internal-detail"),
        ):
            r = self.api("GET", "/api/v1/health")
        self.assert_error(r, 500, "internal_error", "服务器内部错误")
        self.assertNotIn(b"secret-internal-detail", r.raw)
        self.assertNotIn(b"Traceback", r.raw)

    def test_concurrent_requests_are_thread_safe(self) -> None:
        token, _ = self.register_ok("concurrent@example.com")
        emails = [f"multi{i}@example.com" for i in range(6)]
        codes: dict[str, str] = {}
        for email in emails:
            r = self.request_code(email, "register")
            self.assertEqual(r.status, 200, r.body)
            codes[email] = r.body["devCode"]

        base_url = self.harness.base_url

        def register_one(email: str) -> ApiResponse:
            return http_request(
                base_url,
                "POST",
                "/api/v1/auth/register",
                json_body={
                    "email": email,
                    "code": codes[email],
                    "password": "secret123",
                    "nickname": "并发用户",
                },
            )

        def sync_roundtrip(i: int) -> tuple[int, int, int, int]:
            put = http_request(
                base_url,
                "PUT",
                "/api/v1/sync",
                json_body={"version": 1, "writer": i, "items": list(range(10))},
                token=token,
            )
            get = http_request(base_url, "GET", "/api/v1/sync", token=token)
            me = http_request(base_url, "GET", "/api/v1/auth/me", token=token)
            health = http_request(base_url, "GET", "/api/v1/health")
            return put.status, get.status, me.status, health.status

        with concurrent.futures.ThreadPoolExecutor(max_workers=8) as pool:
            register_results = list(pool.map(register_one, emails))
            sync_results = list(pool.map(sync_roundtrip, range(16)))

        for result in register_results:
            self.assertEqual(result.status, 201, result.raw[:300])
        for statuses in sync_results:
            self.assertEqual(statuses, (200, 200, 200, 200))

        final = self.api("GET", "/api/v1/sync", token=token)
        self.assertEqual(final.status, 200)
        self.assertEqual(final.body["data"]["version"], 1)
        self.assertIn(final.body["data"]["writer"], range(16))
        with self.server.db.transaction(immediate=False) as conn:
            user_count = conn.execute("SELECT COUNT(*) AS n FROM users").fetchone()["n"]
            session_count = conn.execute("SELECT COUNT(*) AS n FROM sessions").fetchone()["n"]
        self.assertEqual(user_count, 7)
        self.assertEqual(session_count, 7)


class ConfigTests(unittest.TestCase):
    def test_defaults(self) -> None:
        config = Config.from_env({})
        self.assertEqual(config.host, "127.0.0.1")
        self.assertEqual(config.port, 8787)
        self.assertEqual(config.db_path, nomi_server.DEFAULT_DB_PATH)
        self.assertTrue(str(config.db_path).replace("\\", "/").endswith("server/data/nomi.db"))
        self.assertFalse(config.dev_mode)
        self.assertEqual(config.smtp_host, "")
        self.assertFalse(config.mail_configured)
        self.assertEqual(config.smtp_port, 465)
        self.assertTrue(config.smtp_ssl)
        self.assertFalse(config.smtp_starttls)
        self.assertEqual(config.token_days, 30)
        self.assertEqual(config.code_ttl_seconds, 600)
        self.assertEqual(config.code_cooldown_seconds, 60)
        self.assertEqual(config.pbkdf2_iterations, 210_000)
        self.assertGreaterEqual(config.pbkdf2_iterations, 210_000)

    def test_overrides(self) -> None:
        env = {
            "NOMI_HOST": "0.0.0.0",
            "NOMI_PORT": "9001",
            "NOMI_DB": "/tmp/nomi-custom.db",
            "NOMI_DEV_MODE": "1",
            "NOMI_SMTP_HOST": "smtp.example.com",
            "NOMI_SMTP_USER": "mailer@example.com",
            "NOMI_SMTP_PASS": "s3cret",
            "NOMI_TOKEN_DAYS": "7",
            "NOMI_CODE_TTL_SECONDS": "120",
            "NOMI_CODE_COOLDOWN_SECONDS": "5",
            "NOMI_PBKDF2_ITERATIONS": "300000",
            "NOMI_CODE_PEPPER": "pepper-value",
        }
        config = Config.from_env(env)
        self.assertEqual(config.host, "0.0.0.0")
        self.assertEqual(config.port, 9001)
        self.assertEqual(config.db_path, Path("/tmp/nomi-custom.db"))
        self.assertTrue(config.dev_mode)
        self.assertTrue(config.mail_configured)
        self.assertEqual(config.smtp_host, "smtp.example.com")
        self.assertEqual(config.smtp_user, "mailer@example.com")
        self.assertEqual(config.smtp_pass, "s3cret")
        self.assertEqual(config.smtp_from, "mailer@example.com")  # default from user
        self.assertEqual(config.smtp_port, 465)  # default with SSL on
        self.assertTrue(config.smtp_ssl)
        self.assertFalse(config.smtp_starttls)
        self.assertEqual(config.token_days, 7)
        self.assertEqual(config.code_ttl_seconds, 120)
        self.assertEqual(config.code_cooldown_seconds, 5)
        self.assertEqual(config.pbkdf2_iterations, 300_000)
        self.assertEqual(config.code_pepper, "pepper-value")

        custom_from = Config.from_env({**env, "NOMI_SMTP_FROM": "Nomi <hi@example.com>"})
        self.assertEqual(custom_from.smtp_from, "Nomi <hi@example.com>")
        bare = Config.from_env({"NOMI_SMTP_HOST": "h"})
        self.assertEqual(bare.smtp_from, "noreply@localhost")
        self.assertEqual(bare.smtp_port, 465)

    def test_smtp_ssl_starttls_port_defaults(self) -> None:
        # SSL=0 -> port 587, plain unless STARTTLS requested.
        c = Config.from_env({"NOMI_SMTP_HOST": "h", "NOMI_SMTP_SSL": "0"})
        self.assertFalse(c.smtp_ssl)
        self.assertFalse(c.smtp_starttls)
        self.assertEqual(c.smtp_port, 587)
        # SSL=0 + STARTTLS=1 -> port 587 + STARTTLS.
        c = Config.from_env({"NOMI_SMTP_HOST": "h", "NOMI_SMTP_SSL": "0", "NOMI_SMTP_STARTTLS": "1"})
        self.assertFalse(c.smtp_ssl)
        self.assertTrue(c.smtp_starttls)
        self.assertEqual(c.smtp_port, 587)
        # STARTTLS=1 alone implies SSL off + port 587.
        c = Config.from_env({"NOMI_SMTP_HOST": "h", "NOMI_SMTP_STARTTLS": "1"})
        self.assertFalse(c.smtp_ssl)
        self.assertTrue(c.smtp_starttls)
        self.assertEqual(c.smtp_port, 587)
        # SSL=1 + STARTTLS=1 -> implicit TLS wins.
        c = Config.from_env({"NOMI_SMTP_HOST": "h", "NOMI_SMTP_SSL": "1", "NOMI_SMTP_STARTTLS": "1"})
        self.assertTrue(c.smtp_ssl)
        self.assertFalse(c.smtp_starttls)
        self.assertEqual(c.smtp_port, 465)
        # Explicit port wins.
        c = Config.from_env({"NOMI_SMTP_HOST": "h", "NOMI_SMTP_PORT": "2525", "NOMI_SMTP_SSL": "0"})
        self.assertEqual(c.smtp_port, 2525)

    def test_invalid_values_raise(self) -> None:
        bad_envs = [
            {"NOMI_PORT": "abc"},
            {"NOMI_PORT": "70000"},
            {"NOMI_PORT": "-1"},
            {"NOMI_SMTP_PORT": "0"},
            {"NOMI_TOKEN_DAYS": "0"},
            {"NOMI_CODE_TTL_SECONDS": "-1"},
            {"NOMI_CODE_COOLDOWN_SECONDS": "-5"},
            {"NOMI_PBKDF2_ITERATIONS": "1000"},
        ]
        for env in bad_envs:
            with self.subTest(env=env):
                with self.assertRaises(ValueError):
                    Config.from_env(env)

    def test_boolean_parsing(self) -> None:
        for value, expected in [("1", True), ("true", True), ("TRUE", True), ("0", False), ("false", False), ("", False)]:
            with self.subTest(value=value):
                self.assertIs(Config.from_env({"NOMI_DEV_MODE": value}).dev_mode, expected)
        self.assertFalse(Config.from_env({"NOMI_DEV_MODE": "0"}).dev_mode)
        self.assertFalse(Config.from_env({}).dev_mode)

    def test_zero_cooldown_and_zero_ttl_allowed(self) -> None:
        c = Config.from_env({"NOMI_CODE_COOLDOWN_SECONDS": "0", "NOMI_CODE_TTL_SECONDS": "0"})
        self.assertEqual(c.code_cooldown_seconds, 0)
        self.assertEqual(c.code_ttl_seconds, 0)


class CliEntryPointTests(unittest.TestCase):
    def test_script_entry_point_serves_health_and_dev_code(self) -> None:
        with tempfile.TemporaryDirectory(prefix="nomi-cli-test-") as tmp:
            with socket.socket() as probe:
                probe.bind(("127.0.0.1", 0))
                port = probe.getsockname()[1]
            env = os.environ.copy()
            env.update(
                {
                    "NOMI_HOST": "127.0.0.1",
                    "NOMI_PORT": str(port),
                    "NOMI_DB": str(Path(tmp) / "cli.db"),
                    "NOMI_DEV_MODE": "1",
                    "NOMI_CODE_COOLDOWN_SECONDS": "0",
                }
            )
            for key in ("NOMI_SMTP_HOST", "NOMI_SMTP_USER", "NOMI_SMTP_PASS"):
                env.pop(key, None)
            proc = subprocess.Popen(
                [sys.executable, str(REPO_ROOT / "server" / "nomi_server.py")],
                cwd=str(REPO_ROOT),
                env=env,
                stdout=subprocess.DEVNULL,
                stderr=subprocess.PIPE,
                text=True,
                encoding="utf-8",
                errors="replace",
            )
            try:
                base_url = f"http://127.0.0.1:{port}"
                health: ApiResponse | None = None
                deadline = time.time() + 20
                while time.time() < deadline:
                    if proc.poll() is not None:
                        stderr = proc.stderr.read() if proc.stderr else ""
                        self.fail(f"server exited early ({proc.returncode}): {stderr}")
                    try:
                        health = http_request(base_url, "GET", "/api/v1/health")
                        break
                    except (urllib.error.URLError, ConnectionError, OSError):
                        time.sleep(0.05)
                self.assertIsNotNone(health, "server did not start in time")
                assert health is not None
                self.assertEqual(health.status, 200)
                self.assertEqual(
                    health.body,
                    {"ok": True, "service": "nomi-account", "mailConfigured": False, "devMode": True},
                )
                self.assertTrue((Path(tmp) / "cli.db").exists())
                code_resp = http_request(
                    base_url,
                    "POST",
                    "/api/v1/auth/email-code",
                    json_body={"email": "cli@example.com", "purpose": "register"},
                )
                self.assertEqual(code_resp.status, 200, code_resp.body)
                self.assertRegex(code_resp.body["devCode"], CODE_RE)
            finally:
                if proc.poll() is None:
                    proc.terminate()
                try:
                    proc.wait(timeout=10)
                except subprocess.TimeoutExpired:
                    proc.kill()
                    proc.wait(timeout=10)
                if proc.stderr is not None:
                    proc.stderr.close()


if __name__ == "__main__":
    unittest.main(verbosity=2)
