"""Nomi account & cloud-sync reference server (API v1).

Python 3.12 standard library only. Run with::

    python server/nomi_server.py
    python -m server.nomi_server

Configuration is read from environment variables; see ``server/README.md``
and ``docs/account-sync-api.md`` (the authoritative API contract).
"""

from __future__ import annotations

import hashlib
import hmac
import json
import logging
import os
import re
import secrets
import smtplib
import sqlite3
import ssl
import sys
import threading
import time
from collections import deque
from contextlib import contextmanager
from dataclasses import dataclass, field
from email.message import EmailMessage
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from typing import Any, Callable, Iterator, Mapping, NamedTuple
from urllib.parse import parse_qs, unquote, urlsplit

logger = logging.getLogger("nomi")

# ---------------------------------------------------------------------------
# Constants
# ---------------------------------------------------------------------------

API_PREFIX = "/api/v1"

DEFAULT_HOST = "127.0.0.1"
DEFAULT_PORT = 8787
DEFAULT_DB_PATH = Path(__file__).resolve().parent / "data" / "nomi.db"

DEFAULT_PBKDF2_ITERATIONS = 210_000
MIN_PBKDF2_ITERATIONS = 10_000
PASSWORD_SALT_BYTES = 16
MAX_PASSWORD_LENGTH = 256
MAX_NICKNAME_LENGTH = 30
MAX_SIGNATURE_LENGTH = 100
MAX_EMAIL_LENGTH = 254

MAX_CODE_ATTEMPTS = 5
CODE_DIGITS = 6

DEFAULT_TOKEN_DAYS = 30
DEFAULT_CODE_TTL_SECONDS = 600
DEFAULT_CODE_COOLDOWN_SECONDS = 60

JSON_BODY_LIMIT = 64 * 1024
SYNC_BODY_LIMIT = 2 * 1024 * 1024  # 2 MiB
_MAX_DRAIN_BYTES = 8 * 1024 * 1024  # drain up to 8 MiB past the limit for 413
SMTP_TIMEOUT_SECONDS = 15

PURPOSES = ("register", "reset", "login", "change_email", "delete")
AUTH_REQUIRED_PURPOSES = ("change_email", "delete")

_EMAIL_LOCAL_RE = re.compile(
    r"^[A-Za-z0-9!#$%&'*+/=?^_`{|}~-]+(?:\.[A-Za-z0-9!#$%&'*+/=?^_`{|}~-]+)*$"
)
_EMAIL_DOMAIN_RE = re.compile(
    r"^(?=.{1,253}$)(?:[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?\.)+[A-Za-z]{2,63}$"
)
_CODE_RE = re.compile(r"^[0-9]{6}$")

_CODE_ACTIONS = {
    "register": "注册诺眠账号",
    "reset": "重置诺眠账号密码",
    "login": "登录诺眠账号",
    "change_email": "更换诺眠账号邮箱",
    "delete": "注销诺眠账号",
}


# ---------------------------------------------------------------------------
# Errors & small helpers
# ---------------------------------------------------------------------------


class ApiError(Exception):
    """An error that maps directly onto the documented JSON error shape."""

    def __init__(
        self,
        status: int,
        code: str,
        message: str,
        headers: Mapping[str, str] | None = None,
    ) -> None:
        super().__init__(message)
        self.status = status
        self.code = code
        self.message = message
        self.headers = dict(headers or {})


def now_ms() -> int:
    """Current Unix time in milliseconds."""
    return int(time.time() * 1000)


def _require_utf8(value: str, code: str, message: str) -> str:
    """Reject strings containing lone surrogates (from JSON ``\\uD800`` escapes)."""
    try:
        value.encode("utf-8")
    except UnicodeEncodeError:
        raise ApiError(400, code, message) from None
    return value


def normalize_email(value: Any) -> str:
    """Validate and normalize an email address (strip + lowercase)."""
    if not isinstance(value, str):
        raise ApiError(400, "invalid_email", "邮箱格式不正确")
    email = _require_utf8(value.strip(), "invalid_email", "邮箱格式不正确").lower()
    if not email or len(email) > MAX_EMAIL_LENGTH or "@" not in email:
        raise ApiError(400, "invalid_email", "邮箱格式不正确")
    local, sep, domain = email.partition("@")
    if not sep or not local or not domain:
        raise ApiError(400, "invalid_email", "邮箱格式不正确")
    if len(local) > 64 or not _EMAIL_LOCAL_RE.fullmatch(local):
        raise ApiError(400, "invalid_email", "邮箱格式不正确")
    if not _EMAIL_DOMAIN_RE.fullmatch(domain):
        raise ApiError(400, "invalid_email", "邮箱格式不正确")
    return email


def validate_password(value: Any) -> str:
    """Validate a new password: at least 6 characters, at most 256."""
    if not isinstance(value, str):
        raise ApiError(400, "invalid_password", "密码至少需要 6 位")
    value = _require_utf8(value, "invalid_password", "密码格式不正确")
    if len(value) < 6:
        raise ApiError(400, "invalid_password", "密码至少需要 6 位")
    if len(value) > MAX_PASSWORD_LENGTH:
        raise ApiError(
            400, "invalid_password", f"密码最多 {MAX_PASSWORD_LENGTH} 位"
        )
    return value


def validate_nickname(value: Any) -> str:
    """Validate and trim a nickname (1-30 characters after trimming)."""
    if not isinstance(value, str):
        raise ApiError(400, "invalid_nickname", "昵称长度需为 1–30 个字符")
    value = _require_utf8(value, "invalid_nickname", "昵称格式不正确").strip()
    if not 1 <= len(value) <= MAX_NICKNAME_LENGTH:
        raise ApiError(400, "invalid_nickname", "昵称长度需为 1–30 个字符")
    return value


def validate_signature(value: Any) -> str:
    """Validate a signature (0-100 characters, preserved as provided)."""
    if not isinstance(value, str):
        raise ApiError(400, "invalid_signature", "签名最多 100 个字符")
    value = _require_utf8(value, "invalid_signature", "签名格式不正确")
    if len(value) > MAX_SIGNATURE_LENGTH:
        raise ApiError(400, "invalid_signature", "签名最多 100 个字符")
    return value


def parse_code(value: Any) -> str:
    """Validate the shape of a 6-digit email verification code."""
    if not isinstance(value, str):
        raise ApiError(400, "invalid_code", "请输入 6 位邮箱验证码")
    code = value.strip()
    if not _CODE_RE.fullmatch(code):
        raise ApiError(400, "invalid_code", "请输入 6 位邮箱验证码")
    return code


# ---------------------------------------------------------------------------
# Password & token cryptography
# ---------------------------------------------------------------------------


def hash_password(
    password: str, iterations: int = DEFAULT_PBKDF2_ITERATIONS
) -> str:
    """Hash a password with PBKDF2-HMAC-SHA256 and a random salt.

    Stored format: ``pbkdf2_sha256$<iterations>$<salt_hex>$<digest_hex>``.
    """
    if iterations < 1:
        raise ValueError("iterations must be positive")
    salt = secrets.token_bytes(PASSWORD_SALT_BYTES)
    digest = hashlib.pbkdf2_hmac(
        "sha256", password.encode("utf-8"), salt, iterations
    )
    return f"pbkdf2_sha256${iterations}${salt.hex()}${digest.hex()}"


def verify_password(password: str, stored: str) -> bool:
    """Verify a password against a stored PBKDF2 hash in constant time."""
    if not isinstance(password, str) or not isinstance(stored, str):
        return False
    try:
        scheme, iter_text, salt_hex, digest_hex = stored.split("$")
        if scheme != "pbkdf2_sha256":
            return False
        iterations = int(iter_text, 10)
        salt = bytes.fromhex(salt_hex)
        expected = bytes.fromhex(digest_hex)
    except (ValueError, AttributeError):
        return False
    if iterations < 1 or iterations > 10_000_000 or not salt or not expected:
        return False
    try:
        actual = hashlib.pbkdf2_hmac(
            "sha256", password.encode("utf-8"), salt, iterations
        )
    except (ValueError, UnicodeEncodeError):
        return False
    return hmac.compare_digest(actual, expected)


def hash_token(token: str) -> str:
    """Session tokens are high-entropy random values; store only SHA-256."""
    return hashlib.sha256(token.encode("utf-8")).hexdigest()


# ---------------------------------------------------------------------------
# Configuration
# ---------------------------------------------------------------------------

_TRUE_VALUES = {"1", "true", "yes", "on"}
_FALSE_VALUES = {"0", "false", "no", "off", ""}


def _parse_bool(raw: str | None, default: bool) -> bool:
    if raw is None:
        return default
    value = raw.strip().lower()
    if value in _TRUE_VALUES:
        return True
    if value in _FALSE_VALUES:
        return False
    return default


def _env_int(
    env: Mapping[str, str],
    name: str,
    default: int,
    *,
    minimum: int | None = None,
    maximum: int | None = None,
) -> int:
    raw = env.get(name)
    if raw is None or raw.strip() == "":
        return default
    try:
        value = int(raw.strip(), 10)
    except ValueError:
        raise ValueError(f"环境变量 {name} 必须是整数，当前值: {raw!r}") from None
    if minimum is not None and value < minimum:
        raise ValueError(f"环境变量 {name} 不能小于 {minimum}")
    if maximum is not None and value > maximum:
        raise ValueError(f"环境变量 {name} 不能大于 {maximum}")
    return value


@dataclass(frozen=True)
class Config:
    """Server configuration (see ``Config.from_env``)."""

    host: str = DEFAULT_HOST
    port: int = DEFAULT_PORT
    db_path: Path = field(default_factory=lambda: DEFAULT_DB_PATH)
    dev_mode: bool = False

    smtp_host: str = ""
    smtp_port: int = 465
    smtp_user: str = ""
    smtp_pass: str = ""
    smtp_from: str = ""
    smtp_ssl: bool = True
    smtp_starttls: bool = False

    token_days: int = DEFAULT_TOKEN_DAYS
    code_ttl_seconds: int = DEFAULT_CODE_TTL_SECONDS
    code_cooldown_seconds: int = DEFAULT_CODE_COOLDOWN_SECONDS
    pbkdf2_iterations: int = DEFAULT_PBKDF2_ITERATIONS
    # Optional pepper for verification-code HMACs. When empty, a random
    # pepper is generated once and persisted in the DB ``meta`` table.
    code_pepper: str = ""
    # Admin web console token (set NOMI_ADMIN_TOKEN to enable /admin and admin APIs).
    admin_token: str = ""
    # Set NOMI_TRUST_PROXY=1 only when the server is behind a trusted local reverse proxy
    # (Nginx/Caddy), so X-Forwarded-For can be used for per-IP rate limiting.
    trust_proxy: bool = False
    # In-memory IP rate limiting for auth/admin endpoints; auto-disabled in dev_mode unless overridden.
    rate_limit: bool = True
    # Daily caps (UTC day) to control Brevo free-tier mail quota and abuse: 0 = unlimited.
    daily_signup_limit: int = 30
    daily_code_limit: int = 120

    @property
    def mail_configured(self) -> bool:
        return bool(self.smtp_host.strip())

    @classmethod
    def from_env(cls, env: Mapping[str, str] | None = None) -> "Config":
        source = os.environ if env is None else env

        host = (source.get("NOMI_HOST") or DEFAULT_HOST).strip() or DEFAULT_HOST
        port = _env_int(source, "NOMI_PORT", DEFAULT_PORT, minimum=0, maximum=65535)

        db_raw = (source.get("NOMI_DB") or "").strip()
        db_path = Path(db_raw).expanduser() if db_raw else DEFAULT_DB_PATH

        dev_mode = source.get("NOMI_DEV_MODE") is not None and _parse_bool(
            source.get("NOMI_DEV_MODE"), False
        )

        smtp_host = (source.get("NOMI_SMTP_HOST") or "").strip()
        smtp_user = source.get("NOMI_SMTP_USER") or ""
        smtp_pass = source.get("NOMI_SMTP_PASS") or ""
        smtp_from = (source.get("NOMI_SMTP_FROM") or "").strip()
        if not smtp_from:
            smtp_from = smtp_user.strip() or "noreply@localhost"

        ssl_raw = source.get("NOMI_SMTP_SSL")
        starttls_raw = source.get("NOMI_SMTP_STARTTLS")
        if ssl_raw is None and starttls_raw is not None and _parse_bool(
            starttls_raw, False
        ):
            # NOMI_SMTP_STARTTLS=1 alone implies an implicit-TLS-off setup.
            smtp_ssl = False
        else:
            smtp_ssl = _parse_bool(ssl_raw, True)
        smtp_starttls = _parse_bool(starttls_raw, False)
        if smtp_ssl:
            smtp_starttls = False  # implicit TLS and STARTTLS are exclusive

        smtp_port = _env_int(
            source,
            "NOMI_SMTP_PORT",
            465 if smtp_ssl else 587,
            minimum=1,
            maximum=65535,
        )

        token_days = _env_int(
            source, "NOMI_TOKEN_DAYS", DEFAULT_TOKEN_DAYS, minimum=1
        )
        code_ttl_seconds = _env_int(
            source, "NOMI_CODE_TTL_SECONDS", DEFAULT_CODE_TTL_SECONDS, minimum=0
        )
        code_cooldown_seconds = _env_int(
            source,
            "NOMI_CODE_COOLDOWN_SECONDS",
            DEFAULT_CODE_COOLDOWN_SECONDS,
            minimum=0,
        )
        pbkdf2_iterations = _env_int(
            source,
            "NOMI_PBKDF2_ITERATIONS",
            DEFAULT_PBKDF2_ITERATIONS,
            minimum=MIN_PBKDF2_ITERATIONS,
        )
        code_pepper = (source.get("NOMI_CODE_PEPPER") or "").strip()
        admin_token = (source.get("NOMI_ADMIN_TOKEN") or "").strip()
        trust_proxy = _parse_bool(source.get("NOMI_TRUST_PROXY"), False)
        rate_limit = _parse_bool(source.get("NOMI_RATE_LIMIT"), not dev_mode)
        daily_signup_limit = _env_int(source, "NOMI_DAILY_SIGNUP_LIMIT", 30, minimum=0)
        daily_code_limit = _env_int(source, "NOMI_DAILY_CODE_LIMIT", 120, minimum=0)

        return cls(
            host=host,
            port=port,
            db_path=db_path,
            dev_mode=dev_mode,
            smtp_host=smtp_host,
            smtp_port=smtp_port,
            smtp_user=smtp_user,
            smtp_pass=smtp_pass,
            smtp_from=smtp_from,
            smtp_ssl=smtp_ssl,
            smtp_starttls=smtp_starttls,
            token_days=token_days,
            code_ttl_seconds=code_ttl_seconds,
            code_cooldown_seconds=code_cooldown_seconds,
            pbkdf2_iterations=pbkdf2_iterations,
            code_pepper=code_pepper,
            admin_token=admin_token,
            trust_proxy=trust_proxy,
            rate_limit=rate_limit,
            daily_signup_limit=daily_signup_limit,
            daily_code_limit=daily_code_limit,
        )


# ---------------------------------------------------------------------------
# SQLite storage
# ---------------------------------------------------------------------------

SCHEMA_SQL = """
CREATE TABLE IF NOT EXISTS users (
    id             TEXT PRIMARY KEY,
    email          TEXT NOT NULL UNIQUE,
    nickname       TEXT NOT NULL,
    signature      TEXT NOT NULL DEFAULT '',
    password_hash  TEXT NOT NULL,
    email_verified INTEGER NOT NULL DEFAULT 1,
    disabled       INTEGER NOT NULL DEFAULT 0,
    created_at     INTEGER NOT NULL,
    updated_at     INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS sessions (
    token_hash TEXT PRIMARY KEY,
    user_id    TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    created_at INTEGER NOT NULL,
    expires_at INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_sessions_user_id ON sessions(user_id);

CREATE TABLE IF NOT EXISTS email_codes (
    id         INTEGER PRIMARY KEY AUTOINCREMENT,
    email      TEXT NOT NULL,
    purpose    TEXT NOT NULL,
    user_id    TEXT REFERENCES users(id) ON DELETE CASCADE,
    code_hash  TEXT NOT NULL,
    created_at INTEGER NOT NULL,
    expires_at INTEGER NOT NULL,
    attempts   INTEGER NOT NULL DEFAULT 0,
    used       INTEGER NOT NULL DEFAULT 0,
    active     INTEGER NOT NULL DEFAULT 0
);
CREATE INDEX IF NOT EXISTS idx_email_codes_lookup
    ON email_codes(email, purpose, id);
CREATE INDEX IF NOT EXISTS idx_email_codes_user ON email_codes(user_id);

CREATE TABLE IF NOT EXISTS sync_docs (
    user_id    TEXT PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
    data       TEXT NOT NULL,
    updated_at INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS meta (
    key   TEXT PRIMARY KEY,
    value TEXT NOT NULL
);
"""


class Database:
    """Tiny SQLite helper: one short-lived connection per operation."""

    def __init__(self, path: Path | str) -> None:
        self.path = Path(path)
        self.path.parent.mkdir(parents=True, exist_ok=True)
        self._init_schema()

    def _connect(self) -> sqlite3.Connection:
        conn = sqlite3.connect(
            str(self.path), timeout=30.0, isolation_level=None
        )
        conn.row_factory = sqlite3.Row
        conn.execute("PRAGMA foreign_keys = ON")
        conn.execute("PRAGMA busy_timeout = 15000")
        return conn

    def _init_schema(self) -> None:
        conn = self._connect()
        try:
            conn.execute("PRAGMA journal_mode = WAL")
            conn.execute("PRAGMA synchronous = NORMAL")
            conn.executescript(SCHEMA_SQL)
            cols = {r[1] for r in conn.execute("PRAGMA table_info(users)").fetchall()}
            if "disabled" not in cols:
                conn.execute("ALTER TABLE users ADD COLUMN disabled INTEGER NOT NULL DEFAULT 0")
        finally:
            conn.close()

    @contextmanager
    def transaction(self, immediate: bool = True) -> Iterator[sqlite3.Connection]:
        """Yield a connection inside a transaction, commit or roll back."""
        conn = self._connect()
        try:
            conn.execute("BEGIN IMMEDIATE" if immediate else "BEGIN")
            try:
                yield conn
                conn.execute("COMMIT")
            except BaseException:
                try:
                    conn.execute("ROLLBACK")
                except sqlite3.Error:
                    pass
                raise
        finally:
            conn.close()


# ---------------------------------------------------------------------------
# Mailers
# ---------------------------------------------------------------------------


class MailerError(RuntimeError):
    """Raised when a verification email cannot be delivered."""


class SmtpMailer:
    """Send verification codes via SMTP (implicit TLS, STARTTLS or plain)."""

    def __init__(self, config: Config) -> None:
        self.host = config.smtp_host.strip()
        self.port = int(config.smtp_port)
        self.user = config.smtp_user
        self.password = config.smtp_pass
        from_addr = (config.smtp_from or self.user or "noreply@localhost").strip()
        self.from_addr = from_addr or "noreply@localhost"
        self.use_ssl = bool(config.smtp_ssl)
        self.use_starttls = bool(config.smtp_starttls) and not self.use_ssl
        self.timeout = SMTP_TIMEOUT_SECONDS

    def _build_message(
        self, to_email: str, purpose: str, code: str, ttl_seconds: int
    ) -> EmailMessage:
        minutes = max(1, (int(ttl_seconds) + 59) // 60)
        action = _CODE_ACTIONS.get(purpose, "进行账号安全验证")
        message = EmailMessage()
        message["Subject"] = "【诺眠】邮箱验证码"
        message["From"] = self.from_addr
        message["To"] = to_email
        message.set_content(
            "您好：\n\n"
            f"您正在{action}，本次邮箱验证码为：\n\n"
            f"    {code}\n\n"
            f"验证码 {minutes} 分钟内有效，仅可使用一次，请勿泄露给他人。\n"
            "如果这不是您本人的操作，请忽略本邮件。\n"
        )
        return message

    def send_code(
        self, to_email: str, purpose: str, code: str, ttl_seconds: int
    ) -> None:
        message = self._build_message(to_email, purpose, code, ttl_seconds)
        smtp: smtplib.SMTP | None = None
        try:
            if self.use_ssl:
                smtp = smtplib.SMTP_SSL(
                    self.host,
                    self.port,
                    timeout=self.timeout,
                    context=ssl.create_default_context(),
                )
            else:
                smtp = smtplib.SMTP(self.host, self.port, timeout=self.timeout)
            smtp.ehlo()
            if self.use_starttls:
                smtp.starttls(context=ssl.create_default_context())
                smtp.ehlo()
            if self.user:
                smtp.login(self.user, self.password)
            smtp.send_message(message)
        except Exception as exc:  # noqa: BLE001 - surfaced as a generic 502
            raise MailerError(f"{type(exc).__name__}: {exc}") from exc
        finally:
            if smtp is not None:
                try:
                    smtp.quit()
                except Exception:  # noqa: BLE001
                    try:
                        smtp.close()
                    except Exception:  # noqa: BLE001
                        pass


class CodeCheckResult(NamedTuple):
    ok: bool
    message: str


# ---------------------------------------------------------------------------
# Application server
# ---------------------------------------------------------------------------


class NomiServer(ThreadingHTTPServer):
    """Threading HTTP server holding config, DB and mailer."""

    daemon_threads = True
    allow_reuse_address = True

    def __init__(
        self,
        config: Config,
        mailer: Any | None = None,
        clock: Callable[[], int] | None = None,
    ) -> None:
        self.config = config
        self.logger = logger
        self._clock = clock or now_ms
        self.db = Database(config.db_path)
        self._init_code_pepper()
        self._dummy_password_hash = hash_password(
            "nomi-dummy-password", max(1, int(config.pbkdf2_iterations))
        )
        self._rate_lock = threading.Lock()
        self._rate_hits: dict[str, deque[float]] = {}
        if mailer is not None:
            self.mailer = mailer
        elif config.mail_configured:
            self.mailer = SmtpMailer(config)
        else:
            self.mailer = None
        super().__init__((config.host, config.port), NomiRequestHandler)

    # -- infrastructure ----------------------------------------------------

    def rate_allow(self, key: str, limit: int, window_seconds: float) -> bool:
        """In-memory sliding-window rate limiter (per IP / bucket). Returns False when over limit."""
        if limit <= 0 or not self.config.rate_limit or self.config.dev_mode:
            return True
        now = time.monotonic()
        cutoff = now - window_seconds
        with self._rate_lock:
            dq = self._rate_hits.get(key)
            if dq is None:
                dq = deque()
                self._rate_hits[key] = dq
            while dq and dq[0] < cutoff:
                dq.popleft()
            if len(dq) >= limit:
                return False
            dq.append(now)
            if len(self._rate_hits) > 20000:
                # opportunistic cleanup of old buckets to bound memory under attack
                for k in list(self._rate_hits.keys()):
                    q = self._rate_hits[k]
                    if not q or q[-1] < cutoff:
                        self._rate_hits.pop(k, None)
            return True

    def now_ms(self) -> int:
        return int(self._clock())

    @staticmethod
    def _utc_day_start_ms(now: int) -> int:
        return now - (now % 86400000)

    def count_signups_today(self) -> int:
        start = self._utc_day_start_ms(self.now_ms())
        with self.db.transaction(immediate=False) as conn:
            return int(conn.execute(
                "SELECT COUNT(*) FROM users WHERE created_at >= ?", (start,)
            ).fetchone()[0])

    def count_codes_today(self) -> int:
        start = self._utc_day_start_ms(self.now_ms())
        with self.db.transaction(immediate=False) as conn:
            return int(conn.execute(
                "SELECT COUNT(*) FROM email_codes WHERE created_at >= ?", (start,)
            ).fetchone()[0])

    def _init_code_pepper(self) -> None:
        configured = (self.config.code_pepper or "").strip()
        if configured:
            self._code_pepper = configured.encode("utf-8")
            return
        with self.db.transaction() as conn:
            row = conn.execute(
                "SELECT value FROM meta WHERE key = 'code_pepper'"
            ).fetchone()
            if row is None:
                value = secrets.token_hex(32)
                conn.execute(
                    "INSERT INTO meta(key, value) VALUES ('code_pepper', ?)",
                    (value,),
                )
            else:
                value = row["value"]
        self._code_pepper = value.encode("ascii")

    def hash_code(
        self, purpose: str, email: str, user_id: str | None, code: str
    ) -> str:
        message = f"{purpose}\n{email}\n{user_id or ''}\n{code}".encode("utf-8")
        return hmac.new(self._code_pepper, message, hashlib.sha256).hexdigest()

    def verify_dummy_password(self, password: str) -> None:
        """Burn similar CPU time when the email does not exist (login)."""
        verify_password(password, self._dummy_password_hash)

    # -- user helpers ------------------------------------------------------

    @staticmethod
    def public_user(row: sqlite3.Row) -> dict[str, Any]:
        return {
            "id": row["id"],
            "email": row["email"],
            "nickname": row["nickname"],
            "signature": row["signature"],
            "emailVerified": bool(row["email_verified"]),
            "createdAt": int(row["created_at"]),
            "updatedAt": int(row["updated_at"]),
        }

    def find_user_by_email(self, email: str) -> sqlite3.Row | None:
        with self.db.transaction(immediate=False) as conn:
            return conn.execute(
                "SELECT * FROM users WHERE email = ?", (email,)
            ).fetchone()

    @staticmethod
    def allocate_user_id(conn: sqlite3.Connection) -> str:
        for _ in range(20):
            candidate = "u_" + secrets.token_hex(4)  # u_ + 8 hex chars
            exists = conn.execute(
                "SELECT 1 FROM users WHERE id = ?", (candidate,)
            ).fetchone()
            if exists is None:
                return candidate
        raise RuntimeError("Could not allocate a unique user id")

    # -- sessions ----------------------------------------------------------

    def create_session(
        self, conn: sqlite3.Connection, user_id: str, now: int
    ) -> tuple[str, int]:
        token = secrets.token_urlsafe(32)
        token_hash = hash_token(token)
        expires_at = now + self.config.token_days * 86_400_000
        conn.execute(
            "DELETE FROM sessions WHERE user_id = ? AND expires_at <= ?",
            (user_id, now),
        )
        conn.execute(
            "INSERT INTO sessions(token_hash, user_id, created_at, expires_at) "
            "VALUES (?, ?, ?, ?)",
            (token_hash, user_id, now, expires_at),
        )
        return token, expires_at

    def authenticate(self, token: str) -> sqlite3.Row | None:
        token_hash = hash_token(token)
        with self.db.transaction(immediate=False) as conn:
            row = conn.execute(
                "SELECT u.id, u.email, u.nickname, u.signature, u.password_hash, "
                "       u.email_verified, u.disabled, u.created_at, u.updated_at, "
                "       s.token_hash AS session_token_hash, "
                "       s.expires_at AS session_expires_at "
                "FROM sessions s JOIN users u ON u.id = s.user_id "
                "WHERE s.token_hash = ?",
                (token_hash,),
            ).fetchone()
        if row is None:
            return None
        now = self.now_ms()
        if int(row["session_expires_at"]) <= now:
            with self.db.transaction() as conn:
                conn.execute(
                    "DELETE FROM sessions WHERE token_hash = ? AND expires_at <= ?",
                    (token_hash, now),
                )
            return None
        return row

    # -- verification codes ------------------------------------------------

    def _enforce_cooldown(
        self, conn: sqlite3.Connection, email: str, purpose: str
    ) -> None:
        cooldown = int(self.config.code_cooldown_seconds)
        if cooldown <= 0:
            return
        now = self.now_ms()
        row = conn.execute(
            "SELECT MAX(created_at) AS last_created FROM email_codes "
            "WHERE email = ? AND purpose = ?",
            (email, purpose),
        ).fetchone()
        last_created = row["last_created"] if row is not None else None
        if last_created is None:
            return
        elapsed = max(0, now - int(last_created))
        cooldown_ms = cooldown * 1000
        if elapsed < cooldown_ms:
            remaining_ms = cooldown_ms - elapsed
            retry_after = max(1, (remaining_ms + 999) // 1000)
            raise ApiError(
                429,
                "rate_limited",
                f"验证码发送过于频繁，请在 {retry_after} 秒后重试",
                headers={"Retry-After": str(retry_after)},
            )

    def issue_code(
        self, purpose: str, email: str, user_id: str | None
    ) -> str | None:
        """Create and deliver a code. Returns the code in dev/no-SMTP mode.

        SMTP failures raise ``ApiError(502, "mail_send_failed", ...)`` after
        deleting the pending code row, so no usable code is left behind and
        earlier still-active codes are untouched.
        """
        cfg = self.config
        code = f"{secrets.randbelow(10 ** CODE_DIGITS):0{CODE_DIGITS}d}"
        code_hash = self.hash_code(purpose, email, user_id, code)
        ttl_ms = int(cfg.code_ttl_seconds) * 1000

        if self.mailer is None:
            # Only reachable in dev mode (handler returns 503 otherwise).
            with self.db.transaction() as conn:
                self._enforce_cooldown(conn, email, purpose)
                now = self.now_ms()
                conn.execute(
                    "UPDATE email_codes SET used = 1, active = 0 "
                    "WHERE email = ? AND purpose = ? AND used = 0",
                    (email, purpose),
                )
                conn.execute(
                    "INSERT INTO email_codes(email, purpose, user_id, code_hash, "
                    "created_at, expires_at, attempts, used, active) "
                    "VALUES (?, ?, ?, ?, ?, ?, 0, 0, 1)",
                    (email, purpose, user_id, code_hash, now, now + ttl_ms),
                )
            # NOMI_DEV_MODE=1 without SMTP: log the code to stderr.
            self.logger.warning(
                "开发模式验证码（未配置 SMTP）：email=%s purpose=%s code=%s "
                "expires_in=%ss",
                email,
                purpose,
                code,
                cfg.code_ttl_seconds,
            )
            return code

        with self.db.transaction() as conn:
            self._enforce_cooldown(conn, email, purpose)
            now = self.now_ms()
            # Opportunistically drop stale pending rows from crashed requests.
            conn.execute(
                "DELETE FROM email_codes WHERE active = 0 AND used = 0 "
                "AND created_at < ?",
                (now - max(int(cfg.code_ttl_seconds), 600) * 1000,),
            )
            cur = conn.execute(
                "INSERT INTO email_codes(email, purpose, user_id, code_hash, "
                "created_at, expires_at, attempts, used, active) "
                "VALUES (?, ?, ?, ?, ?, ?, 0, 0, 0)",
                (email, purpose, user_id, code_hash, now, now + ttl_ms),
            )
            code_id = cur.lastrowid

        try:
            self.mailer.send_code(
                email, purpose, code, int(cfg.code_ttl_seconds)
            )
        except Exception as exc:  # noqa: BLE001 - mapped to a generic 502
            self.logger.error(
                "验证码邮件发送失败：email=%s purpose=%s error=%s: %s",
                email,
                purpose,
                type(exc).__name__,
                exc,
            )
            with self.db.transaction() as conn:
                conn.execute(
                    "DELETE FROM email_codes WHERE id = ? AND active = 0",
                    (code_id,),
                )
            raise ApiError(
                502, "mail_send_failed", "验证码邮件发送失败，请稍后重试"
            ) from None

        with self.db.transaction() as conn:
            conn.execute(
                "UPDATE email_codes SET used = 1, active = 0 "
                "WHERE email = ? AND purpose = ? AND used = 0 AND id <> ?",
                (email, purpose, code_id),
            )
            conn.execute(
                "UPDATE email_codes SET active = 1 WHERE id = ? AND used = 0",
                (code_id,),
            )
        return None

    def verify_code(
        self,
        email: str,
        purpose: str,
        code: str,
        user_id: str | None,
    ) -> CodeCheckResult:
        """Verify and consume a code; wrong guesses count toward the limit."""
        now = self.now_ms()
        candidate_hash = self.hash_code(purpose, email, user_id, code)
        with self.db.transaction() as conn:
            row = conn.execute(
                "SELECT id, code_hash, expires_at, attempts FROM email_codes "
                "WHERE email = ? AND purpose = ? AND user_id IS ? "
                "  AND active = 1 AND used = 0 "
                "ORDER BY id DESC LIMIT 1",
                (email, purpose, user_id),
            ).fetchone()
            if row is None:
                latest = conn.execute(
                    "SELECT used, attempts FROM email_codes "
                    "WHERE email = ? AND purpose = ? AND user_id IS ? "
                    "ORDER BY id DESC LIMIT 1",
                    (email, purpose, user_id),
                ).fetchone()
                if (
                    latest is not None
                    and int(latest["used"]) == 1
                    and int(latest["attempts"]) >= MAX_CODE_ATTEMPTS
                ):
                    return CodeCheckResult(False, "验证码错误次数过多，请重新获取")
                return CodeCheckResult(False, "验证码不正确或已失效")
            code_id = int(row["id"])
            if now >= int(row["expires_at"]):
                conn.execute(
                    "UPDATE email_codes SET used = 1, active = 0 WHERE id = ?",
                    (code_id,),
                )
                return CodeCheckResult(False, "验证码已过期，请重新获取")
            attempts = int(row["attempts"])
            if attempts >= MAX_CODE_ATTEMPTS:
                conn.execute(
                    "UPDATE email_codes SET used = 1, active = 0 WHERE id = ?",
                    (code_id,),
                )
                return CodeCheckResult(False, "验证码错误次数过多，请重新获取")
            if not hmac.compare_digest(candidate_hash, row["code_hash"]):
                attempts += 1
                locked = attempts >= MAX_CODE_ATTEMPTS
                conn.execute(
                    "UPDATE email_codes SET attempts = ?, used = ?, active = ? "
                    "WHERE id = ?",
                    (attempts, 1 if locked else 0, 0 if locked else 1, code_id),
                )
                if locked:
                    return CodeCheckResult(False, "验证码错误次数过多，请重新获取")
                return CodeCheckResult(False, "验证码不正确或已失效")
            conn.execute(
                "UPDATE email_codes SET used = 1, active = 0 WHERE id = ?",
                (code_id,),
            )
            return CodeCheckResult(True, "")


# ---------------------------------------------------------------------------
# HTTP handler
# ---------------------------------------------------------------------------


def _reject_json_constant(value: str) -> Any:
    raise ValueError(f"Invalid JSON constant: {value}")


ROUTES: dict[tuple[str, str], str] = {
    ("GET", f"{API_PREFIX}/health"): "_handle_health",
    ("POST", f"{API_PREFIX}/auth/email-code"): "_handle_email_code",
    ("POST", f"{API_PREFIX}/auth/register"): "_handle_register",
    ("POST", f"{API_PREFIX}/auth/login"): "_handle_login",
    ("POST", f"{API_PREFIX}/auth/login-code"): "_handle_login_code",
    ("GET", f"{API_PREFIX}/auth/me"): "_handle_me",
    ("POST", f"{API_PREFIX}/auth/logout"): "_handle_logout",
    ("PATCH", f"{API_PREFIX}/account"): "_handle_patch_account",
    # POST alias: Java's HttpURLConnection rejects PATCH on some runtimes (and Android clients
    # otherwise need reflection/override hacks), so the Android app uses POST for profile updates.
    ("POST", f"{API_PREFIX}/account"): "_handle_patch_account",
    ("DELETE", f"{API_PREFIX}/account"): "_handle_delete_account",
    ("POST", f"{API_PREFIX}/account/password"): "_handle_change_password",
    ("POST", f"{API_PREFIX}/account/email"): "_handle_change_email",
    ("POST", f"{API_PREFIX}/auth/password/reset"): "_handle_password_reset",
    ("GET", f"{API_PREFIX}/sync"): "_handle_get_sync",
    ("PUT", f"{API_PREFIX}/sync"): "_handle_put_sync",
}

KNOWN_PATHS = frozenset(path for _, path in ROUTES)


def _allowed_methods_for(path: str) -> tuple[str, ...]:
    return tuple(method for method, p in ROUTES if p == path)


class NomiRequestHandler(BaseHTTPRequestHandler):
    timeout = 15
    """HTTP/1.1 JSON API handler. One connection is used per request."""

    protocol_version = "HTTP/1.1"
    server_version = "NomiAccount/1.0"
    # Socket timeout so a stalled client cannot pin a worker thread forever.
    timeout = 30

    server: NomiServer

    # -- plumbing ----------------------------------------------------------

    def version_string(self) -> str:
        return self.server_version

    def log_request(self, code: Any = "-", size: Any = "-") -> None:
        # Concise access log: method + path (without query) + status only.
        try:
            path = urlsplit(self.path).path
        except Exception:  # noqa: BLE001
            path = "-"
        logger.info(
            "%s %s %s",
            getattr(self, "command", None) or "-",
            path,
            getattr(code, "value", code),
        )

    def log_message(self, format: str, *args: Any) -> None:
        # Suppress the default noisy stderr logging (and never log bodies).
        logger.debug("%s - %s", self.address_string(), format % args)

    def send_error(
        self, code: int, message: str | None = None, explain: str | None = None
    ) -> None:
        """Replace the default HTML error page with the JSON error shape."""
        try:
            status = int(code)
            if status == 501:
                self._send_json(
                    405,
                    {
                        "ok": False,
                        "code": "method_not_allowed",
                        "error": "不支持的请求方法",
                    },
                    {"Allow": "GET, POST, PUT, PATCH, DELETE"},
                )
            elif status == 400:
                self._send_json(
                    400,
                    {
                        "ok": False,
                        "code": "invalid_request",
                        "error": "请求格式不正确",
                    },
                )
            else:
                self._send_json(
                    status,
                    {"ok": False, "code": "http_error", "error": "请求无法处理"},
                )
        except Exception:  # noqa: BLE001 - client went away
            self.close_connection = True

    def _send_json(
        self,
        status: int,
        payload: Mapping[str, Any],
        extra_headers: Mapping[str, str] | None = None,
    ) -> None:
        body = json.dumps(payload, ensure_ascii=False, separators=(",", ":")).encode(
            "utf-8"
        )
        self.close_connection = True
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.send_header("X-Content-Type-Options", "nosniff")
        self._send_security_headers()
        if extra_headers:
            for key, value in extra_headers.items():
                self.send_header(key, value)
        self.send_header("Connection", "close")
        self.end_headers()
        if getattr(self, "command", None) == "HEAD":
            return
        try:
            self.wfile.write(body)
        except (BrokenPipeError, ConnectionResetError, ConnectionAbortedError):
            pass

    def _client_ip(self) -> str:
        if self.server.config.trust_proxy:
            xff = (self.headers.get("X-Forwarded-For") or "").split(",")[0].strip()
            if xff:
                return xff[:64]
        try:
            return str(self.client_address[0])[:64]
        except Exception:
            return "unknown"

    def _trusted_https(self) -> bool:
        if self.server.config.trust_proxy and (self.headers.get("X-Forwarded-Proto") or "").lower() == "https":
            return True
        return False

    def _rate_limit(self, bucket: str, limit: int, window_seconds: float) -> None:
        ip = self._client_ip()
        if not self.server.rate_allow(f"{bucket}:{ip}", limit, window_seconds):
            raise ApiError(429, "rate_limited", "请求过于频繁，请稍后再试", {"Retry-After": str(int(window_seconds))})

    def _send_security_headers(self) -> None:
        self.send_header("Referrer-Policy", "no-referrer")
        self.send_header("X-Frame-Options", "DENY")
        self.send_header("Permissions-Policy", "geolocation=(), microphone=(), camera=()")

    def _send_html(self, status: int, html: str, csp: str | None = None) -> None:
        body = html.encode("utf-8")
        self.close_connection = True
        self.send_response(status)
        self.send_header("Content-Type", "text/html; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.send_header("X-Content-Type-Options", "nosniff")
        self._send_security_headers()
        if csp is None:
            csp = ("default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; "
                   "img-src 'self' data:; connect-src 'self'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'")
        self.send_header("Content-Security-Policy", csp)
        self.send_header("Connection", "close")
        self.end_headers()
        if getattr(self, "command", None) == "HEAD":
            return
        try:
            self.wfile.write(body)
        except (BrokenPipeError, ConnectionResetError, ConnectionAbortedError):
            pass

    # -- HTTP method entry points -----------------------------------------

    def do_GET(self) -> None:  # noqa: N802
        self._dispatch()

    def do_POST(self) -> None:  # noqa: N802
        self._dispatch()

    def do_PUT(self) -> None:  # noqa: N802
        self._dispatch()

    def do_PATCH(self) -> None:  # noqa: N802
        self._dispatch()

    def do_DELETE(self) -> None:  # noqa: N802
        self._dispatch()

    def do_HEAD(self) -> None:  # noqa: N802
        self._dispatch()

    def do_OPTIONS(self) -> None:  # noqa: N802
        self._dispatch()

    def _dispatch(self) -> None:
        method = self.command
        try:
            split = urlsplit(self.path)
            path = split.path
            query = parse_qs(split.query)
        except ValueError:
            path = ""
            query = {}
        if method in ("GET", "HEAD") and path in ("/", "/index.html"):
            if not self.server.rate_allow(f"landing:{self._client_ip()}", 120, 60.0):
                self._send_json(429, {"ok": False, "code": "rate_limited", "error": "请求过于频繁，请稍后再试"}, {"Retry-After": "60"})
                return
            self._send_html(
                200,
                LANDING_HTML,
                "default-src 'none'; style-src 'unsafe-inline'; img-src 'self' data:; "
                "base-uri 'none'; form-action 'none'; frame-ancestors 'none'",
            )
            return
        if method == "GET" and (path == "/admin" or path == "/admin/"):
            self._send_html(200, ADMIN_HTML)
            return
        if path.startswith(f"{API_PREFIX}/admin/"):
            self._dispatch_admin(method, path, query)
            return
        handler_name = ROUTES.get((method, path))
        if handler_name is None:
            if path in KNOWN_PATHS:
                allowed = ", ".join(_allowed_methods_for(path))
                self._send_json(
                    405,
                    {
                        "ok": False,
                        "code": "method_not_allowed",
                        "error": "不支持的请求方法",
                    },
                    {"Allow": allowed},
                )
            else:
                self._send_json(
                    404,
                    {"ok": False, "code": "not_found", "error": "接口不存在"},
                )
            return
        try:
            status, payload = getattr(self, handler_name)()
            self._send_json(status, payload)
        except ApiError as exc:
            self._send_json(
                exc.status,
                {"ok": False, "code": exc.code, "error": exc.message},
                exc.headers,
            )
        except Exception:  # noqa: BLE001 - never leak stack traces to clients
            logger.exception(
                "处理请求时发生未预期错误：%s %s", method, path
            )
            self._send_json(
                500,
                {
                    "ok": False,
                    "code": "internal_error",
                    "error": "服务器内部错误",
                },
            )

    # -- request parsing helpers ------------------------------------------

    def _drain_body(self, length: int) -> None:
        """Discard an oversized (but bounded) request body before replying.

        Closing a socket with unread request bytes can reset the connection
        before the client reads the 413 response, so moderately oversized
        bodies are drained in chunks. Truly huge bodies are not read.
        """
        remaining = length
        try:
            while remaining > 0:
                chunk = self.rfile.read(min(65_536, remaining))
                if not chunk:
                    break
                remaining -= len(chunk)
        except OSError:
            pass

    def _read_body(self, max_bytes: int, too_large_message: str) -> bytes:
        if self.headers.get("Transfer-Encoding"):
            raise ApiError(400, "invalid_request", "不支持分块传输编码")
        raw_length = self.headers.get("Content-Length")
        if raw_length is None:
            return b""
        try:
            length = int(raw_length.strip(), 10)
        except (AttributeError, ValueError):
            raise ApiError(400, "invalid_request", "Content-Length 无效") from None
        if length < 0:
            raise ApiError(400, "invalid_request", "Content-Length 无效")
        if length > max_bytes:
            if length <= max_bytes + _MAX_DRAIN_BYTES:
                self._drain_body(length)
            self.close_connection = True
            raise ApiError(413, "payload_too_large", too_large_message)
        if length == 0:
            return b""
        data = self.rfile.read(length)
        if len(data) != length:
            raise ApiError(400, "invalid_request", "请求体不完整")
        return data

    def _json_object_body(
        self, max_bytes: int = JSON_BODY_LIMIT, too_large_message: str = "请求体过大"
    ) -> dict[str, Any]:
        raw = self._read_body(max_bytes, too_large_message)
        if not raw:
            raise ApiError(
                400, "invalid_json", "请求体不能为空，且必须是 JSON 对象"
            )
        try:
            text = raw.decode("utf-8")
        except UnicodeDecodeError:
            raise ApiError(
                400, "invalid_json", "请求体必须是 UTF-8 编码的 JSON"
            ) from None
        if text.startswith("\ufeff"):
            text = text[1:]
        try:
            obj = json.loads(text, parse_constant=_reject_json_constant)
        except (ValueError, RecursionError):
            raise ApiError(400, "invalid_json", "请求体不是合法的 JSON") from None
        if not isinstance(obj, dict):
            raise ApiError(400, "invalid_json", "请求体必须是 JSON 对象")
        return obj

    def _bearer_token(self) -> str | None:
        header = self.headers.get("Authorization")
        if not header:
            return None
        parts = header.strip().split(None, 1)
        if len(parts) != 2 or parts[0].lower() != "bearer":
            return None
        token = parts[1].strip()
        return token or None

    def _auth_required(self) -> sqlite3.Row:
        token = self._bearer_token()
        if not token:
            raise ApiError(401, "unauthorized", "请先登录")
        user = self.server.authenticate(token)
        if user is None:
            raise ApiError(401, "unauthorized", "登录已失效，请重新登录")
        if "disabled" in user.keys() and user["disabled"]:
            raise ApiError(403, "account_disabled", "账号已被禁用，请联系管理员")
        return user

    # -- admin web console APIs ---------------------------------------------

    def _admin_required(self) -> None:
        expected = (self.server.config.admin_token or "").strip()
        if not expected:
            raise ApiError(503, "admin_disabled", "未配置管理员令牌（请设置环境变量 NOMI_ADMIN_TOKEN）")
        token = (self.headers.get("X-Admin-Token") or "").strip()
        if not token:
            auth = self.headers.get("Authorization") or ""
            if auth.lower().startswith("bearer "):
                token = auth[7:].strip()
        if not token or not hmac.compare_digest(token, expected):
            raise ApiError(401, "admin_unauthorized", "管理员令牌不正确")

    def _dispatch_admin(self, method: str, path: str, query: dict[str, list[str]]) -> None:
        try:
            ip = self._client_ip()
            if not self.server.rate_allow(f"admin_req:{ip}", 180, 60.0):
                raise ApiError(429, "rate_limited", "请求过于频繁，请稍后再试", {"Retry-After": "60"})
            try:
                self._admin_required()
            except ApiError as auth_exc:
                if auth_exc.status == 401:
                    if not self.server.rate_allow(f"admin_fail:{ip}", 10, 600.0):
                        raise ApiError(429, "rate_limited", "管理员令牌错误次数过多，请 10 分钟后再试", {"Retry-After": "600"})
                raise
            base = f"{API_PREFIX}/admin"
            if method == "GET" and path == f"{base}/stats":
                status, payload = self._admin_stats()
            elif method == "GET" and path == f"{base}/users":
                q = (query.get("q") or [""])[0]
                try:
                    limit = max(1, min(200, int((query.get("limit") or ["50"])[0])))
                except ValueError:
                    limit = 50
                try:
                    offset = max(0, int((query.get("offset") or ["0"])[0]))
                except ValueError:
                    offset = 0
                status, payload = self._admin_users(q, limit, offset)
            elif method == "GET" and path.startswith(f"{base}/users/"):
                uid = unquote(path[len(f"{base}/users/"):]).strip("/")
                if not uid:
                    raise ApiError(400, "invalid_user", "缺少用户 ID")
                status, payload = self._admin_user_detail(uid)
            elif method == "POST" and path.startswith(f"{base}/users/") and path.endswith("/disable"):
                uid = unquote(path[len(f"{base}/users/"):-len("/disable")]).strip("/")
                body = self._json_object_body()
                status, payload = self._admin_set_disabled(uid, bool(body.get("disabled")))
            elif method == "DELETE" and path.startswith(f"{base}/users/"):
                uid = unquote(path[len(f"{base}/users/"):]).strip("/")
                if not uid:
                    raise ApiError(400, "invalid_user", "缺少用户 ID")
                status, payload = self._admin_delete_user(uid)
            else:
                raise ApiError(404, "not_found", "管理接口不存在")
            self._send_json(status, payload)
        except ApiError as exc:
            self._send_json(
                exc.status,
                {"ok": False, "code": exc.code, "error": exc.message},
                exc.headers,
            )
        except Exception:  # noqa: BLE001
            logger.exception("管理接口异常：%s %s", method, path)
            self._send_json(500, {"ok": False, "code": "internal_error", "error": "服务器内部错误"})

    @staticmethod
    def _admin_user_row(row: sqlite3.Row) -> dict[str, Any]:
        return {
            "id": row["id"],
            "email": row["email"],
            "nickname": row["nickname"],
            "signature": row["signature"],
            "emailVerified": bool(row["email_verified"]),
            "disabled": bool(row["disabled"]),
            "createdAt": int(row["created_at"]),
            "updatedAt": int(row["updated_at"]),
        }

    def _admin_stats(self) -> tuple[int, dict[str, Any]]:
        now = int(time.time() * 1000)
        week_ago = now - 7 * 24 * 3600 * 1000
        with self.server.db.transaction(immediate=False) as conn:
            users = conn.execute("SELECT COUNT(*) FROM users").fetchone()[0]
            disabled = conn.execute("SELECT COUNT(*) FROM users WHERE disabled = 1").fetchone()[0]
            verified = conn.execute("SELECT COUNT(*) FROM users WHERE email_verified = 1").fetchone()[0]
            new7 = conn.execute("SELECT COUNT(*) FROM users WHERE created_at >= ?", (week_ago,)).fetchone()[0]
            sessions = conn.execute("SELECT COUNT(*) FROM sessions WHERE expires_at > ?", (now,)).fetchone()[0]
            active7 = conn.execute(
                "SELECT COUNT(DISTINCT user_id) FROM sessions WHERE created_at >= ?", (week_ago,)
            ).fetchone()[0]
            sync_docs = conn.execute("SELECT COUNT(*) FROM sync_docs").fetchone()[0]
            sync_bytes = conn.execute("SELECT COALESCE(SUM(LENGTH(data)), 0) FROM sync_docs").fetchone()[0]
            sync_rows = conn.execute("SELECT data FROM sync_docs").fetchall()
            codes = conn.execute("SELECT COUNT(*) FROM email_codes").fetchone()[0]
            day_start = now - (now % 86400000)
            today_signups = conn.execute(
                "SELECT COUNT(*) FROM users WHERE created_at >= ?", (day_start,)
            ).fetchone()[0]
            today_codes = conn.execute(
                "SELECT COUNT(*) FROM email_codes WHERE created_at >= ?", (day_start,)
            ).fetchone()[0]
        themes: dict[str, int] = {}
        fonts: dict[str, int] = {}
        speeds: list[float] = []
        bookmarks = 0
        book_total = 0
        for r in sync_rows:
            try:
                d = json.loads(r["data"])
                pr = d.get("prefs") if isinstance(d, dict) else None
                if isinstance(pr, dict):
                    t = str(pr.get("read_theme") or "system")
                    themes[t] = themes.get(t, 0) + 1
                    f = str(pr.get("read_font") or "default")
                    fonts[f] = fonts.get(f, 0) + 1
                    sp = pr.get("playback_speed")
                    if isinstance(sp, (int, float)):
                        speeds.append(float(sp))
                if isinstance(d, dict):
                    if isinstance(d.get("books"), dict):
                        book_total += len(d["books"])
                    if isinstance(d.get("bookmarks"), list):
                        bookmarks += len(d["bookmarks"])
            except (ValueError, TypeError):
                continue
        return 200, {
            "ok": True,
            "stats": {
                "users": users,
                "verifiedUsers": verified,
                "disabledUsers": disabled,
                "newUsers7d": new7,
                "activeSessions": sessions,
                "activeUsers7d": active7,
                "syncUsers": sync_docs,
                "syncBytes": sync_bytes,
                "emailCodes": codes,
                "todaySignups": today_signups,
                "todayCodes": today_codes,
                "dailySignupLimit": int(self.server.config.daily_signup_limit),
                "dailyCodeLimit": int(self.server.config.daily_code_limit),
                "avgPlaybackSpeed": round(sum(speeds) / len(speeds), 2) if speeds else None,
                "themePrefs": themes,
                "fontPrefs": fonts,
                "booksSynced": book_total,
                "bookmarksSynced": bookmarks,
            },
        }

    def _admin_users(self, q: str, limit: int, offset: int) -> tuple[int, dict[str, Any]]:
        q = (q or "").strip()
        like = f"%{q}%"
        where = ""
        params: list[Any] = []
        if q:
            where = "WHERE u.email LIKE ? OR u.nickname LIKE ? OR u.id LIKE ?"
            params = [like, like, like]
        now = int(time.time() * 1000)
        with self.server.db.transaction(immediate=False) as conn:
            total = conn.execute(f"SELECT COUNT(*) FROM users u {where}", params).fetchone()[0]
            rows = conn.execute(
                f"SELECT u.id, u.email, u.nickname, u.signature, u.email_verified, u.disabled, "
                f"u.created_at, u.updated_at, "
                f"(SELECT COUNT(*) FROM sessions s WHERE s.user_id = u.id AND s.expires_at > ?) AS active_sessions, "
                f"(SELECT COUNT(*) FROM sync_docs sd WHERE sd.user_id = u.id) AS has_sync, "
                f"(SELECT sd.updated_at FROM sync_docs sd WHERE sd.user_id = u.id) AS sync_updated_at, "
                f"(SELECT LENGTH(sd.data) FROM sync_docs sd WHERE sd.user_id = u.id) AS sync_bytes "
                f"FROM users u {where} ORDER BY u.created_at DESC LIMIT ? OFFSET ?",
                [now, *params, limit, offset],
            ).fetchall()
        items = []
        for r in rows:
            items.append({
                "id": r["id"],
                "email": r["email"],
                "nickname": r["nickname"],
                "signature": r["signature"],
                "emailVerified": bool(r["email_verified"]),
                "disabled": bool(r["disabled"]),
                "createdAt": int(r["created_at"]),
                "updatedAt": int(r["updated_at"]),
                "activeSessions": int(r["active_sessions"] or 0),
                "syncUpdatedAt": int(r["sync_updated_at"]) if r["sync_updated_at"] is not None else 0,
                "syncBytes": int(r["sync_bytes"] or 0),
            })
        return 200, {"ok": True, "total": total, "limit": limit, "offset": offset, "users": items}

    def _admin_user_detail(self, uid: str) -> tuple[int, dict[str, Any]]:
        now = int(time.time() * 1000)
        with self.server.db.transaction(immediate=False) as conn:
            row = conn.execute("SELECT * FROM users WHERE id = ?", (uid,)).fetchone()
            if row is None:
                raise ApiError(404, "user_not_found", "用户不存在")
            sessions = conn.execute(
                "SELECT COUNT(*) FROM sessions WHERE user_id = ? AND expires_at > ?", (uid, now)
            ).fetchone()[0]
            sd = conn.execute("SELECT data, updated_at FROM sync_docs WHERE user_id = ?", (uid,)).fetchone()
        info = self._admin_user_row(row)
        info["activeSessions"] = int(sessions)
        info["syncUpdatedAt"] = int(sd["updated_at"]) if sd is not None else 0
        info["syncBytes"] = len(sd["data"]) if sd is not None else 0
        prefs: dict[str, Any] = {}
        sync_data: Any = None
        summary = {"books": 0, "bookmarks": 0, "history": 0}
        if sd is not None:
            try:
                sync_data = json.loads(sd["data"])
                if isinstance(sync_data, dict):
                    pr = sync_data.get("prefs")
                    if isinstance(pr, dict):
                        prefs = pr
                    if isinstance(sync_data.get("books"), dict):
                        summary["books"] = len(sync_data["books"])
                    if isinstance(sync_data.get("bookmarks"), list):
                        summary["bookmarks"] = len(sync_data["bookmarks"])
                    if isinstance(sync_data.get("history"), list):
                        summary["history"] = len(sync_data["history"])
            except (ValueError, TypeError):
                pass
        info["syncSummary"] = summary
        info["prefs"] = prefs
        info["syncData"] = sync_data
        return 200, {"ok": True, "user": info}

    def _admin_set_disabled(self, uid: str, disabled: bool) -> tuple[int, dict[str, Any]]:
        now = int(time.time() * 1000)
        with self.server.db.transaction() as conn:
            row = conn.execute("SELECT * FROM users WHERE id = ?", (uid,)).fetchone()
            if row is None:
                raise ApiError(404, "user_not_found", "用户不存在")
            conn.execute(
                "UPDATE users SET disabled = ?, updated_at = ? WHERE id = ?",
                (1 if disabled else 0, now, uid),
            )
            if disabled:
                conn.execute("DELETE FROM sessions WHERE user_id = ?", (uid,))
            updated = conn.execute("SELECT * FROM users WHERE id = ?", (uid,)).fetchone()
        assert updated is not None
        return 200, {"ok": True, "user": self._admin_user_row(updated)}

    def _admin_delete_user(self, uid: str) -> tuple[int, dict[str, Any]]:
        with self.server.db.transaction() as conn:
            row = conn.execute("SELECT * FROM users WHERE id = ?", (uid,)).fetchone()
            if row is None:
                raise ApiError(404, "user_not_found", "用户不存在")
            conn.execute("DELETE FROM email_codes WHERE email = ? OR user_id = ?", (row["email"], uid))
            conn.execute("DELETE FROM sync_docs WHERE user_id = ?", (uid,))
            conn.execute("DELETE FROM sessions WHERE user_id = ?", (uid,))
            conn.execute("DELETE FROM users WHERE id = ?", (uid,))
        return 200, {"ok": True, "deleted": uid}

    # -- endpoint handlers -------------------------------------------------

    def _handle_health(self) -> tuple[int, dict[str, Any]]:
        return 200, {
            "ok": True,
            "service": "nomi-account",
            "mailConfigured": self.server.mailer is not None,
            "devMode": bool(self.server.config.dev_mode),
        }

    def _handle_email_code(self) -> tuple[int, dict[str, Any]]:
        self._rate_limit("email_code_min", 6, 60.0)
        self._rate_limit("email_code_hour", 30, 3600.0)
        body = self._json_object_body()
        purpose = body.get("purpose")
        if not isinstance(purpose, str) or purpose not in PURPOSES:
            raise ApiError(400, "invalid_purpose", "验证码用途不正确")
        email = normalize_email(body.get("email"))

        user: sqlite3.Row | None = None
        if purpose in AUTH_REQUIRED_PURPOSES:
            user = self._auth_required()

        existing = self.server.find_user_by_email(email)
        if purpose == "register":
            if existing is not None:
                raise ApiError(
                    409, "email_registered", "该邮箱已注册，请直接登录"
                )
        elif purpose == "reset":
            if existing is None:
                raise ApiError(404, "email_not_registered", "该邮箱尚未注册")
        elif purpose == "login":
            # 验证码登录 / 注册：邮箱存在则登录，不存在则验证通过后自动注册
            if existing is not None and existing["disabled"]:
                raise ApiError(403, "account_disabled", "账号已被禁用，请联系管理员")
        elif purpose == "change_email":
            if existing is not None:
                raise ApiError(409, "email_registered", "该邮箱已被注册")
        else:  # delete
            assert user is not None
            if email != user["email"]:
                raise ApiError(400, "email_mismatch", "邮箱与当前账号不一致")

        if self.server.mailer is None and not self.server.config.dev_mode:
            raise ApiError(
                503, "mail_not_configured", "邮件服务未配置，请联系管理员"
            )
        # daily registration cap: only affects creating new accounts (existing users can still log in)
        signup_limit = int(self.server.config.daily_signup_limit)
        if (purpose == "register" or (purpose == "login" and existing is None)) and signup_limit > 0:
            if self.server.count_signups_today() >= signup_limit:
                raise ApiError(429, "daily_signup_limit", "今日注册名额已满，请明天再试")
        # daily mail/code cap to stay within the Brevo free plan and limit abuse
        code_limit = int(self.server.config.daily_code_limit)
        if code_limit > 0 and self.server.count_codes_today() >= code_limit:
            raise ApiError(429, "daily_code_limit", "今日验证码发送额度已用完，请明天再试")

        code_user_id: str | None
        if purpose == "reset" or purpose == "login":
            code_user_id = existing["id"] if existing is not None else None
        elif user is not None:
            code_user_id = user["id"]
        else:
            code_user_id = None

        dev_code = self.server.issue_code(purpose, email, code_user_id)
        payload: dict[str, Any] = {
            "ok": True,
            "expiresIn": int(self.server.config.code_ttl_seconds),
        }
        if dev_code is not None:
            payload["devCode"] = dev_code
        return 200, payload

    def _handle_register(self) -> tuple[int, dict[str, Any]]:
        self._rate_limit("register_ip", 20, 600.0)
        body = self._json_object_body()
        email = normalize_email(body.get("email"))
        password = validate_password(body.get("password"))
        nickname = validate_nickname(body.get("nickname"))
        code = parse_code(body.get("code"))

        if self.server.find_user_by_email(email) is not None:
            raise ApiError(409, "email_registered", "该邮箱已注册，请直接登录")
        signup_limit = int(self.server.config.daily_signup_limit)
        if signup_limit > 0 and self.server.count_signups_today() >= signup_limit:
            raise ApiError(429, "daily_signup_limit", "今日注册名额已满，请明天再试")

        result = self.server.verify_code(email, "register", code, None)
        if not result.ok:
            raise ApiError(400, "invalid_code", result.message)

        password_hash = hash_password(
            password, self.server.config.pbkdf2_iterations
        )
        try:
            with self.server.db.transaction() as conn:
                if (
                    conn.execute(
                        "SELECT 1 FROM users WHERE email = ?", (email,)
                    ).fetchone()
                    is not None
                ):
                    raise ApiError(
                        409, "email_registered", "该邮箱已注册，请直接登录"
                    )
                now = self.server.now_ms()
                user_id = self.server.allocate_user_id(conn)
                conn.execute(
                    "INSERT INTO users(id, email, nickname, signature, "
                    "password_hash, email_verified, created_at, updated_at) "
                    "VALUES (?, ?, ?, '', ?, 1, ?, ?)",
                    (user_id, email, nickname, password_hash, now, now),
                )
                token, expires_at = self.server.create_session(
                    conn, user_id, now
                )
                row = conn.execute(
                    "SELECT * FROM users WHERE id = ?", (user_id,)
                ).fetchone()
        except sqlite3.IntegrityError:
            raise ApiError(
                409, "email_registered", "该邮箱已注册，请直接登录"
            ) from None
        assert row is not None
        return 201, {
            "ok": True,
            "token": token,
            "expiresAt": expires_at,
            "user": self.server.public_user(row),
        }

    def _handle_login_code(self) -> tuple[int, dict[str, Any]]:
        """邮箱验证码登录 / 注册：验证码正确后，已存在账号直接登录，不存在则自动创建并登录。"""
        self._rate_limit("login_code_ip", 40, 600.0)
        body = self._json_object_body()
        email = normalize_email(body.get("email"))
        code = parse_code(body.get("code"))
        existing = self.server.find_user_by_email(email)
        if existing is None:
            signup_limit = int(self.server.config.daily_signup_limit)
            if signup_limit > 0 and self.server.count_signups_today() >= signup_limit:
                raise ApiError(429, "daily_signup_limit", "今日注册名额已满，请明天再试")
        user_id_for_code = existing["id"] if existing is not None else None
        result = self.server.verify_code(email, "login", code, user_id_for_code)
        if not result.ok:
            raise ApiError(400, "invalid_code", result.message)
        if existing is not None:
            if existing["disabled"]:
                raise ApiError(403, "account_disabled", "账号已被禁用，请联系管理员")
            with self.server.db.transaction() as conn:
                current = conn.execute(
                    "SELECT * FROM users WHERE id = ?", (existing["id"],)
                ).fetchone()
                if current is None:
                    raise ApiError(400, "invalid_code", "验证码不正确或已失效")
                now = self.server.now_ms()
                token, expires_at = self.server.create_session(conn, current["id"], now)
            return 200, {
                "ok": True,
                "token": token,
                "expiresAt": expires_at,
                "user": self.server.public_user(current),
                "created": False,
            }
        # 自动注册新账号（随机不可用密码，只能通过邮箱验证码登录）
        nickname_raw = body.get("nickname")
        nickname = ""
        if isinstance(nickname_raw, str) and nickname_raw.strip():
            nickname = validate_nickname(nickname_raw)
        if not nickname:
            local = email.split("@", 1)[0][:MAX_NICKNAME_LENGTH]
            nickname = validate_nickname(local if local else "读者")
        random_pw = secrets.token_urlsafe(32)
        password_hash = hash_password(random_pw, self.server.config.pbkdf2_iterations)
        try:
            with self.server.db.transaction() as conn:
                race = conn.execute(
                    "SELECT * FROM users WHERE email = ?", (email,)
                ).fetchone()
                if race is not None:
                    now = self.server.now_ms()
                    token, expires_at = self.server.create_session(conn, race["id"], now)
                    return 200, {
                        "ok": True,
                        "token": token,
                        "expiresAt": expires_at,
                        "user": self.server.public_user(race),
                        "created": False,
                    }
                now = self.server.now_ms()
                uid = self.server.allocate_user_id(conn)
                conn.execute(
                    "INSERT INTO users(id, email, nickname, signature, "
                    "password_hash, email_verified, created_at, updated_at) "
                    "VALUES (?, ?, ?, '', ?, 1, ?, ?)",
                    (uid, email, nickname, password_hash, now, now),
                )
                token, expires_at = self.server.create_session(conn, uid, now)
                row = conn.execute("SELECT * FROM users WHERE id = ?", (uid,)).fetchone()
        except sqlite3.IntegrityError:
            raise ApiError(409, "email_registered", "该邮箱已注册，请直接登录") from None
        assert row is not None
        return 201, {
            "ok": True,
            "token": token,
            "expiresAt": expires_at,
            "user": self.server.public_user(row),
            "created": True,
        }

    def _handle_login(self) -> tuple[int, dict[str, Any]]:
        self._rate_limit("password_login_ip", 30, 600.0)
        body = self._json_object_body()
        email = normalize_email(body.get("email"))
        password = body.get("password")
        if not isinstance(password, str):
            raise ApiError(400, "invalid_password", "请输入密码")
        if len(password) > MAX_PASSWORD_LENGTH:
            raise ApiError(400, "invalid_password", "密码最长 256 位")

        user = self.server.find_user_by_email(email)
        if user is None:
            self.server.verify_dummy_password(password)
            raise ApiError(401, "invalid_credentials", "邮箱或密码不正确")
        if user["disabled"]:
            raise ApiError(403, "account_disabled", "账号已被禁用，请联系管理员")
        if not verify_password(password, user["password_hash"]):
            raise ApiError(401, "invalid_credentials", "邮箱或密码不正确")

        with self.server.db.transaction() as conn:
            current = conn.execute(
                "SELECT * FROM users WHERE id = ?", (user["id"],)
            ).fetchone()
            if current is None:
                raise ApiError(401, "invalid_credentials", "邮箱或密码不正确")
            now = self.server.now_ms()
            token, expires_at = self.server.create_session(
                conn, current["id"], now
            )
        return 200, {
            "ok": True,
            "token": token,
            "expiresAt": expires_at,
            "user": self.server.public_user(current),
        }

    def _handle_me(self) -> tuple[int, dict[str, Any]]:
        user = self._auth_required()
        return 200, {"ok": True, "user": self.server.public_user(user)}

    def _handle_logout(self) -> tuple[int, dict[str, Any]]:
        user = self._auth_required()
        with self.server.db.transaction() as conn:
            conn.execute(
                "DELETE FROM sessions WHERE token_hash = ?",
                (user["session_token_hash"],),
            )
        return 200, {"ok": True}

    def _handle_patch_account(self) -> tuple[int, dict[str, Any]]:
        user = self._auth_required()
        body = self._json_object_body()

        nickname: str | None = None
        signature: str | None = None
        has_nickname = "nickname" in body
        has_signature = "signature" in body
        if has_nickname:
            nickname = validate_nickname(body.get("nickname"))
        if has_signature:
            signature = validate_signature(body.get("signature"))
        if not has_nickname and not has_signature:
            return 200, {"ok": True, "user": self.server.public_user(user)}

        now = self.server.now_ms()
        with self.server.db.transaction() as conn:
            if has_nickname and has_signature:
                cur = conn.execute(
                    "UPDATE users SET nickname = ?, signature = ?, updated_at = ? "
                    "WHERE id = ?",
                    (nickname, signature, now, user["id"]),
                )
            elif has_nickname:
                cur = conn.execute(
                    "UPDATE users SET nickname = ?, updated_at = ? WHERE id = ?",
                    (nickname, now, user["id"]),
                )
            else:
                cur = conn.execute(
                    "UPDATE users SET signature = ?, updated_at = ? WHERE id = ?",
                    (signature, now, user["id"]),
                )
            if cur.rowcount == 0:
                raise ApiError(401, "unauthorized", "登录已失效，请重新登录")
            row = conn.execute(
                "SELECT * FROM users WHERE id = ?", (user["id"],)
            ).fetchone()
        if row is None:
            raise ApiError(401, "unauthorized", "登录已失效，请重新登录")
        return 200, {"ok": True, "user": self.server.public_user(row)}

    def _handle_change_password(self) -> tuple[int, dict[str, Any]]:
        user = self._auth_required()
        body = self._json_object_body()
        current = body.get("currentPassword")
        new_password = validate_password(body.get("newPassword"))
        if (
            not isinstance(current, str)
            or not current
            or len(current) > MAX_PASSWORD_LENGTH
            or not verify_password(current, user["password_hash"])
        ):
            raise ApiError(400, "wrong_password", "当前密码不正确")

        new_hash = hash_password(new_password, self.server.config.pbkdf2_iterations)
        now = self.server.now_ms()
        with self.server.db.transaction() as conn:
            cur = conn.execute(
                "UPDATE users SET password_hash = ?, updated_at = ? WHERE id = ?",
                (new_hash, now, user["id"]),
            )
            if cur.rowcount == 0:
                raise ApiError(401, "unauthorized", "登录已失效，请重新登录")
            conn.execute(
                "DELETE FROM sessions WHERE user_id = ? AND token_hash <> ?",
                (user["id"], user["session_token_hash"]),
            )
        return 200, {"ok": True}

    def _handle_change_email(self) -> tuple[int, dict[str, Any]]:
        user = self._auth_required()
        body = self._json_object_body()
        new_email = normalize_email(body.get("newEmail"))
        code = parse_code(body.get("code"))

        if self.server.find_user_by_email(new_email) is not None:
            raise ApiError(409, "email_registered", "该邮箱已被注册")

        result = self.server.verify_code(
            new_email, "change_email", code, user["id"]
        )
        if not result.ok:
            raise ApiError(400, "invalid_code", result.message)

        now = self.server.now_ms()
        try:
            with self.server.db.transaction() as conn:
                if (
                    conn.execute(
                        "SELECT 1 FROM users WHERE email = ?", (new_email,)
                    ).fetchone()
                    is not None
                ):
                    raise ApiError(409, "email_registered", "该邮箱已被注册")
                cur = conn.execute(
                    "UPDATE users SET email = ?, email_verified = 1, updated_at = ? "
                    "WHERE id = ?",
                    (new_email, now, user["id"]),
                )
                if cur.rowcount == 0:
                    raise ApiError(401, "unauthorized", "登录已失效，请重新登录")
                row = conn.execute(
                    "SELECT * FROM users WHERE id = ?", (user["id"],)
                ).fetchone()
        except sqlite3.IntegrityError:
            raise ApiError(409, "email_registered", "该邮箱已被注册") from None
        if row is None:
            raise ApiError(401, "unauthorized", "登录已失效，请重新登录")
        return 200, {"ok": True, "user": self.server.public_user(row)}

    def _handle_password_reset(self) -> tuple[int, dict[str, Any]]:
        body = self._json_object_body()
        email = normalize_email(body.get("email"))
        new_password = validate_password(body.get("newPassword"))
        code = parse_code(body.get("code"))

        user = self.server.find_user_by_email(email)
        if user is None:
            raise ApiError(400, "invalid_code", "验证码不正确或已失效")

        result = self.server.verify_code(email, "reset", code, user["id"])
        if not result.ok:
            raise ApiError(400, "invalid_code", result.message)

        new_hash = hash_password(new_password, self.server.config.pbkdf2_iterations)
        now = self.server.now_ms()
        with self.server.db.transaction() as conn:
            cur = conn.execute(
                "UPDATE users SET password_hash = ?, updated_at = ? WHERE id = ?",
                (new_hash, now, user["id"]),
            )
            if cur.rowcount == 0:
                raise ApiError(400, "invalid_code", "验证码不正确或已失效")
            conn.execute(
                "DELETE FROM sessions WHERE user_id = ?", (user["id"],)
            )
        return 200, {"ok": True}

    def _handle_delete_account(self) -> tuple[int, dict[str, Any]]:
        user = self._auth_required()
        body = self._json_object_body()
        password = body.get("password")
        code = parse_code(body.get("code"))
        if (
            not isinstance(password, str)
            or not password
            or len(password) > MAX_PASSWORD_LENGTH
            or not verify_password(password, user["password_hash"])
        ):
            raise ApiError(400, "wrong_password", "当前密码不正确")

        result = self.server.verify_code(
            user["email"], "delete", code, user["id"]
        )
        if not result.ok:
            raise ApiError(400, "invalid_code", result.message)

        with self.server.db.transaction() as conn:
            conn.execute(
                "DELETE FROM email_codes WHERE email = ? OR user_id = ?",
                (user["email"], user["id"]),
            )
            conn.execute(
                "DELETE FROM sync_docs WHERE user_id = ?", (user["id"],)
            )
            conn.execute(
                "DELETE FROM sessions WHERE user_id = ?", (user["id"],)
            )
            conn.execute("DELETE FROM users WHERE id = ?", (user["id"],))
        return 200, {"ok": True}

    def _handle_get_sync(self) -> tuple[int, dict[str, Any]]:
        user = self._auth_required()
        with self.server.db.transaction(immediate=False) as conn:
            row = conn.execute(
                "SELECT data, updated_at FROM sync_docs WHERE user_id = ?",
                (user["id"],),
            ).fetchone()
        if row is None:
            return 200, {"ok": True, "data": None, "updatedAt": 0}
        try:
            data = json.loads(row["data"])
        except (ValueError, RecursionError):
            logger.error("云端同步数据损坏：user_id=%s", user["id"])
            raise ApiError(500, "internal_error", "服务器内部错误") from None
        return 200, {
            "ok": True,
            "data": data,
            "updatedAt": int(row["updated_at"]),
        }

    def _handle_put_sync(self) -> tuple[int, dict[str, Any]]:
        user = self._auth_required()
        obj = self._json_object_body(SYNC_BODY_LIMIT, "同步数据超过 2 MiB 上限")
        try:
            data_text = json.dumps(
                obj, ensure_ascii=False, separators=(",", ":"), allow_nan=False
            )
        except (TypeError, ValueError, RecursionError):
            raise ApiError(400, "invalid_json", "同步数据无法序列化为 JSON") from None
        now = self.server.now_ms()
        try:
            with self.server.db.transaction() as conn:
                conn.execute(
                    "INSERT INTO sync_docs(user_id, data, updated_at) "
                    "VALUES (?, ?, ?) "
                    "ON CONFLICT(user_id) DO UPDATE SET "
                    "data = excluded.data, updated_at = excluded.updated_at",
                    (user["id"], data_text, now),
                )
        except sqlite3.IntegrityError:
            raise ApiError(401, "unauthorized", "登录已失效，请重新登录") from None
        return 200, {"ok": True, "updatedAt": now}



LANDING_HTML = r"""<!DOCTYPE html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta name="description" content="诺眠 Nomi：本地优先的安卓听书、阅读与音乐伴侣。离线神经网络语音、歌词同步、AI 识谱与音乐、可选邮箱账号云同步。">
<meta name="theme-color" content="#0b1020">
<title>诺眠 Nomi · 本地优先的安卓听书与阅读伴侣</title>
<style>
:root{--bg:#0b1020;--card:rgba(255,255,255,.065);--card2:rgba(255,255,255,.035);--line:rgba(255,255,255,.12);--text:#f4f6fb;--sub:#a9b3c9;--muted:#7d88a1;--brand:#7c9cff;--brand2:#68d6c4;--gold:#e8c47a;--gold-bg:rgba(232,196,122,.12)}
*{box-sizing:border-box}html{scroll-behavior:smooth}
body{margin:0;background:radial-gradient(1100px 620px at 78% -8%,rgba(124,156,255,.22),transparent 60%),radial-gradient(900px 520px at 0% 18%,rgba(104,214,196,.13),transparent 55%),var(--bg);color:var(--text);font:15px/1.7 -apple-system,BlinkMacSystemFont,"Segoe UI","PingFang SC","Hiragino Sans GB","Microsoft YaHei",sans-serif;-webkit-font-smoothing:antialiased}
a{color:inherit;text-decoration:none}
.wrap{max-width:1100px;margin:0 auto;padding:0 22px}
header{padding:20px 0;display:flex;align-items:center;justify-content:space-between;gap:16px}
.brand{display:flex;align-items:center;gap:10px;font-weight:800;font-size:19px;letter-spacing:.5px}
.logo{width:34px;height:34px;border-radius:10px;display:grid;place-items:center;background:linear-gradient(145deg,#7c9cff,#68d6c4);color:#0b1020;font-size:18px;font-weight:900}
.nav{display:flex;align-items:center;gap:18px;color:var(--sub);font-size:13.5px}
.nav a:hover{color:var(--text)}
.btn{display:inline-flex;align-items:center;justify-content:center;gap:8px;border-radius:999px;padding:11px 20px;font-weight:700;font-size:14px;border:1px solid transparent;transition:transform .15s ease,opacity .15s ease}
.btn:hover{transform:translateY(-1px);opacity:.92}
.btn-primary{background:linear-gradient(135deg,#7c9cff,#68d6c4);color:#0b1020;box-shadow:0 10px 30px rgba(104,214,196,.18)}
.btn-ghost{background:var(--card);border-color:var(--line);color:var(--text)}
.btn-gold{background:linear-gradient(135deg,#f2d79f,#d9aa55);color:#231a08}
.hero{padding:66px 0 50px;display:grid;grid-template-columns:1.15fr .85fr;gap:42px;align-items:center}
.eyebrow{display:inline-flex;align-items:center;gap:8px;font-size:12px;color:var(--brand2);background:rgba(104,214,196,.1);border:1px solid rgba(104,214,196,.25);padding:5px 12px;border-radius:999px;margin-bottom:18px}
h1{font-size:clamp(34px,5vw,54px);line-height:1.15;margin:0 0 18px;letter-spacing:-.5px}
h1 span{background:linear-gradient(100deg,#8aa7ff,#7ee1cf);-webkit-background-clip:text;background-clip:text;color:transparent}
.lead{font-size:17px;color:var(--sub);max-width:610px;margin:0 0 28px}
.actions{display:flex;gap:12px;flex-wrap:wrap;margin-bottom:18px}
.meta{display:flex;gap:18px;flex-wrap:wrap;color:var(--muted);font-size:12.5px}
.meta b{color:var(--sub);font-weight:600}
.mock{background:linear-gradient(160deg,rgba(255,255,255,.1),rgba(255,255,255,.035));border:1px solid var(--line);border-radius:26px;padding:18px;box-shadow:0 30px 80px rgba(0,0,0,.35);backdrop-filter:blur(10px)}
.screen{background:#0e1428;border:1px solid rgba(255,255,255,.1);border-radius:18px;padding:18px;min-height:330px;display:flex;flex-direction:column;justify-content:space-between}
.screen .top{display:flex;justify-content:space-between;align-items:center;color:var(--muted);font-size:11px}
.cover{width:74px;height:100px;border-radius:12px;background:linear-gradient(150deg,#4657a8,#273362 55%,#68a9b0);margin:22px auto 14px;box-shadow:0 12px 30px rgba(0,0,0,.35);display:grid;place-items:center;font-size:26px}
.song{text-align:center}.song b{font-size:15px}.song p{margin:2px 0 0;color:var(--muted);font-size:11.5px}
.lyric{text-align:center;color:var(--sub);font-size:12px;line-height:1.9;margin:15px 0}
.lyric .on{color:var(--brand2);font-weight:700}
.bar{height:4px;border-radius:99px;background:rgba(255,255,255,.1);overflow:hidden}.bar i{display:block;width:58%;height:100%;background:linear-gradient(90deg,#7c9cff,#68d6c4)}
.controls{display:flex;justify-content:center;align-items:center;gap:18px;margin-top:12px;color:var(--sub);font-size:17px}
.play{width:38px;height:38px;border-radius:50%;background:linear-gradient(135deg,#7c9cff,#68d6c4);color:#0b1020;display:grid;place-items:center;font-size:14px}
.section{padding:52px 0}
.section-title{font-size:clamp(24px,3.4vw,34px);margin:0 0 8px;letter-spacing:-.2px}
.section-sub{color:var(--sub);margin:0 0 28px;max-width:720px}
.grid{display:grid;grid-template-columns:repeat(3,1fr);gap:14px}
.card{background:var(--card);border:1px solid var(--line);border-radius:18px;padding:20px;backdrop-filter:blur(8px)}
.card .ico{width:38px;height:38px;border-radius:11px;display:grid;place-items:center;background:rgba(124,156,255,.14);border:1px solid rgba(124,156,255,.25);font-size:18px;margin-bottom:12px}
.card h3{margin:0 0 6px;font-size:16px}.card p{margin:0;color:var(--sub);font-size:13.5px;line-height:1.75}
.pro{background:linear-gradient(140deg,rgba(232,196,122,.12),rgba(255,255,255,.04));border:1px solid rgba(232,196,122,.32);border-radius:22px;padding:28px;display:grid;grid-template-columns:1fr 1fr;gap:24px;align-items:center}
.pro h2{margin:0 0 10px;font-size:25px;color:var(--gold)}
.pro p{margin:0 0 16px;color:var(--sub)}
.pro ul{margin:0;padding:0;list-style:none;display:grid;gap:9px}
.pro li{position:relative;padding-left:24px;color:var(--sub);font-size:14px}
.pro li:before{content:"✦";position:absolute;left:0;top:0;color:var(--gold)}
.price{display:flex;gap:10px;flex-wrap:wrap;margin-top:18px}
.pill{border:1px solid rgba(232,196,122,.35);background:var(--gold-bg);color:var(--gold);border-radius:999px;padding:6px 12px;font-size:12px;font-weight:700}
.note{background:var(--card2);border:1px solid var(--line);border-radius:18px;padding:22px;color:var(--sub);font-size:13.5px}
.note b{color:var(--text)}
.note code{background:rgba(255,255,255,.08);border-radius:5px;padding:1px 6px;font-size:12px;color:var(--brand2)}
.two{display:grid;grid-template-columns:1fr 1fr;gap:14px}
footer{border-top:1px solid var(--line);margin-top:30px;padding:26px 0 40px;color:var(--muted);font-size:12.5px}
.foot{display:flex;justify-content:space-between;gap:18px;flex-wrap:wrap}
.foot a{color:var(--sub);margin-right:14px}.foot a:hover{color:var(--text)}
@media (max-width:860px){.hero{grid-template-columns:1fr;padding-top:34px}.mock{max-width:420px;margin:0 auto;width:100%}.grid{grid-template-columns:1fr 1fr}.pro{grid-template-columns:1fr}.nav .hide-m{display:none}}
@media (max-width:560px){.grid,.two{grid-template-columns:1fr}.hero{padding-top:24px}header{padding:14px 0}.btn{padding:10px 15px}.section{padding:38px 0}.card{padding:17px}}
</style>
</head>
<body>
<div class="wrap">
<header>
  <a class="brand" href="/"><span class="logo">眠</span><span>诺眠 <small style="font-weight:500;color:var(--muted);font-size:12px">Nomi</small></span></a>
  <nav class="nav">
    <a class="hide-m" href="#features">功能</a>
    <a class="hide-m" href="#pro">NOMI PRO</a>
    <a class="hide-m" href="#privacy">隐私</a>
    <a class="btn btn-primary" href="https://github.com/xinyuan-ai-China/nomi-reader/releases/latest/download/nomi.apk" target="_blank" rel="noopener noreferrer">下载最新版</a>
  </nav>
</header>

<section class="hero">
  <div>
    <div class="eyebrow">本地优先 · 隐私友好 · 开源 AGPL-3.0</div>
    <h1>把阅读、听书与音乐，<br><span>安静地留在你的设备里。</span></h1>
    <p class="lead">诺眠 Nomi 是一款为安卓打造的本地优先听书与阅读伴侣：离线神经网络语音、沉浸式朗读、歌词同步、AI 识谱与音乐，以及可选的邮箱账号云同步。不登录也能完整使用本地功能。</p>
    <div class="actions">
      <a class="btn btn-primary" href="https://github.com/xinyuan-ai-China/nomi-reader/releases/latest/download/nomi.apk" target="_blank" rel="noopener noreferrer">下载最新版</a>
      <a class="btn btn-ghost" href="https://github.com/xinyuan-ai-China/nomi-reader" target="_blank" rel="noopener noreferrer">查看源码 · AGPL-3.0</a>
    </div>
    <div class="meta">
      <span><b>离线优先</b> 书籍与进度默认仅存本机</span>
      <span><b>邮箱验证码</b> 可选账号与云同步</span>
      <span><b>官方服务</b> HTTPS 加密连接</span>
    </div>
  </div>
  <div class="mock" aria-hidden="true">
    <div class="screen">
      <div class="top"><span>诺眠 Nomi</span><span>朗读 · 音乐</span></div>
      <div>
        <div class="cover">🎧</div>
        <div class="song"><b>夜色温柔，声音也在身边</b><p>离线朗读 · 同步歌词 · 专注陪伴</p></div>
        <div class="lyric"><div>翻开一本书，让文字变成声音</div><div class="on">在忙碌的一天之后，慢慢听一会儿</div><div>书架、进度与书签，留在本机</div></div>
      </div>
      <div>
        <div class="bar"><i></i></div>
        <div class="controls"><span>⏮</span><span class="play">▶</span><span>⏭</span><span style="font-size:12px">1.0×</span></div>
      </div>
    </div>
  </div>
</section>

<section class="section" id="features">
  <h2 class="section-title">为长时间阅读与聆听而设计</h2>
  <p class="section-sub">从书籍解析到离线朗读，从歌词同步到 AI 音乐，核心体验尽量在本机完成，减少对网络的依赖。</p>
  <div class="grid">
    <div class="card"><div class="ico">📚</div><h3>本地优先的书架</h3><p>书籍解析、阅读进度、书签、浏览记录与偏好默认保存在本机；不登录也能使用全部本地功能，数据由你自己掌控。</p></div>
    <div class="card"><div class="ico">🎙️</div><h3>离线神经网络语音</h3><p>内置离线中文语音模型与多种音色，无系统 TTS 也能朗读；支持语速、音调调节、声音保护与音量平衡。</p></div>
    <div class="card"><div class="ico">📖</div><h3>沉浸式朗读与阅读</h3><p>朗读 / 音乐双页左右滑动，文字与歌词区可滚动、点击全屏；支持歌词删除、偏移记忆与联网歌词匹配。</p></div>
    <div class="card"><div class="ico">🎵</div><h3>本地音乐与 AI 音乐</h3><p>读取本地音乐元数据、封面与歌词，支持 AI 识谱（简谱 / 五线谱）、AI 创作歌曲与哄睡音乐。</p></div>
    <div class="card"><div class="ico">🌍</div><h3>发现免费内容来源</h3><p>接入古腾堡 OPDS、维基文库、Openverse、维基共享资源等公开来源，并在页面标注来源与授权。</p></div>
    <div class="card"><div class="ico">☁️</div><h3>可选账号与云同步</h3><p>使用官方账号服务，仅邮箱验证码登录 / 自动注册，无需密码；可同步书籍进度、书签、浏览记录与阅读偏好，也支持 WebDAV / 自定义 HTTP 备份。</p></div>
  </div>
</section>

<section class="section" id="pro">
  <div class="pro">
    <div>
      <h2>NOMI PRO</h2>
      <p>赞助支持诺眠持续更新，同时解锁更完整的云端与声音体验。所有本地阅读与听书基础功能始终免费。</p>
      <div class="price"><span class="pill">¥60 / 年</span><span class="pill">¥6.6 / 月</span></div>
    </div>
    <ul>
      <li>感谢资助与持续更新支持</li>
      <li>账号云端同步：进度 / 书签 / 历史 / 偏好</li>
      <li>解锁 WebDAV / 自定义 HTTP 三方云盘接口</li>
      <li>诺眠专属 TTS 大师声线：云深 / 景行 / 清风 / 墨言</li>
      <li>在应用内「赞助支持」查看微信赞赏码与开通方式</li>
    </ul>
  </div>
</section>

<section class="section" id="privacy">
  <h2 class="section-title">隐私与安全</h2>
  <p class="section-sub">诺眠坚持本地优先：能留在设备里的，尽量不上传；需要网络的功能，也会明确告知并尽量使用加密连接。</p>
  <div class="two">
    <div class="note"><b>默认本地处理</b><br>书籍、音乐文件、朗读缓存与阅读设置默认保存在手机本机；不登录、不开启云同步时，不会向账号服务上传阅读数据。</div>
    <div class="note"><b>官方账号服务固定为 HTTPS</b><br>App 内置官方账号服务地址 <code>https://nomi-reader.duckdns.org</code>，用户无需填写网址，登录令牌不会被重定向到第三方服务器；登录 / 注册仅使用邮箱验证码。</div>
    <div class="note"><b>不保存密码</b><br>客户端只保存登录令牌与公开资料，不保存密码；验证码通过邮件发送并设有有效期、错误次数与每日发送额度。</div>
    <div class="note"><b>开源可审计</b><br>项目以 AGPL-3.0 开源，欢迎自行审阅源码、部署服务端或反馈问题。本应用为工具软件，第三方内容版权归原作者所有。</div>
  </div>
</section>

<footer>
  <div class="foot">
    <div>© 2026 诺眠 Nomi · 本地优先的安卓听书与阅读伴侣</div>
    <div>
      <a href="https://github.com/xinyuan-ai-China/nomi-reader" target="_blank" rel="noopener noreferrer">GitHub 源码</a>
      <a href="https://github.com/xinyuan-ai-China/nomi-reader/releases/latest/download/nomi.apk" target="_blank" rel="noopener noreferrer">下载最新版</a>
    </div>
  </div>
</footer>
</div>
</body>
</html>"""


ADMIN_HTML = r"""<!DOCTYPE html>
<html lang="zh-CN"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>诺眠 · 运营管理后台</title>
<style>
*{box-sizing:border-box}body{margin:0;font-family:system-ui,-apple-system,"Segoe UI",Roboto,"PingFang SC","Microsoft YaHei",sans-serif;background:#0f1118;color:#e9ebf2}
header{display:flex;align-items:center;justify-content:space-between;padding:16px 24px;border-bottom:1px solid #232733;background:#141824}
h1{font-size:18px;margin:0}button{cursor:pointer;border:0;border-radius:8px;padding:8px 14px;font-size:13px;background:#5b5bd6;color:#fff}
button.ghost{background:#232838;color:#cfd4e3}button.danger{background:#a33a3a}button:disabled{opacity:.5;cursor:default}
input{background:#1b2030;border:1px solid #2c3347;color:#e9ebf2;border-radius:8px;padding:9px 12px;font-size:13px;outline:none}
.wrap{max-width:1180px;margin:0 auto;padding:20px}
#login{max-width:420px;margin:80px auto;background:#161b29;border:1px solid #252c3d;border-radius:14px;padding:24px}
#login p{color:#8e96aa;font-size:12px;line-height:1.6}
.cards{display:grid;grid-template-columns:repeat(auto-fit,minmax(160px,1fr));gap:12px;margin:16px 0}
.card{background:#161b29;border:1px solid #252c3d;border-radius:12px;padding:14px}.card .k{font-size:11px;color:#8e96aa}.card .v{font-size:22px;font-weight:700;margin-top:6px}
.bar{display:flex;gap:10px;align-items:center;margin:16px 0}.bar input{flex:1}
table{width:100%;border-collapse:collapse;background:#161b29;border:1px solid #252c3d;border-radius:12px;overflow:hidden}
th,td{padding:10px 12px;text-align:left;font-size:12.5px;border-bottom:1px solid #222838}th{color:#8e96aa;font-weight:500;background:#131826}
tr{cursor:pointer}tr:hover td{background:#192033}.tag{display:inline-block;padding:2px 7px;border-radius:99px;font-size:11px;background:#263048;color:#aeb7cf}.tag.ok{background:#163a2d;color:#74d6a8}.tag.bad{background:#3c1d25;color:#ff9aa8}
#detail{display:none;position:fixed;inset:0;background:rgba(0,0,0,.55);align-items:center;justify-content:flex-end}
#detail .panel{width:min(560px,100%);height:100%;overflow:auto;background:#141927;padding:20px;border-left:1px solid #2a3145}
pre{background:#0f131f;border:1px solid #232a3c;border-radius:10px;padding:12px;font-size:11.5px;white-space:pre-wrap;word-break:break-all;max-height:300px;overflow:auto}
.row{display:flex;gap:8px;flex-wrap:wrap;margin:10px 0}.muted{color:#8e96aa;font-size:12px}
</style></head><body>
<div id="login">
  <h1>诺眠 · 运营管理后台</h1>
  <p>输入服务器环境变量 <b>NOMI_ADMIN_TOKEN</b> 配置的管理员令牌。令牌只保存在本浏览器 localStorage，用于查看统计、管理用户与同步偏好概况。</p>
  <div class="bar"><input id="token" type="password" placeholder="管理员令牌"><button onclick="saveToken()">进入后台</button></div>
  <p id="loginErr" style="color:#ff9aa8"></p>
</div>
<div id="app" class="wrap" style="display:none">
  <header style="margin:-20px -20px 0;padding:14px 20px">
    <h1>诺眠 · 运营管理后台</h1>
    <div class="row" style="margin:0"><button class="ghost" onclick="loadAll()">刷新</button><button class="ghost" onclick="logout()">退出</button></div>
  </header>
  <div class="cards" id="cards"></div>
  <div class="bar"><input id="q" placeholder="搜索邮箱 / 昵称 / 用户 ID" onkeydown="if(event.key==='Enter')loadUsers()"><button onclick="loadUsers()">搜索用户</button></div>
  <div class="muted" id="userCount"></div>
  <table><thead><tr><th>用户</th><th>邮箱</th><th>状态</th><th>同步</th><th>注册时间</th><th>最近同步</th></tr></thead><tbody id="rows"></tbody></table>
</div>
<div id="detail" onclick="if(event.target===this)closeDetail()"><div class="panel" id="detailBody"></div></div>
<script>
let token=localStorage.getItem('nomi_admin_token')||'';
function esc(s){return String(s==null?'':s).replace(/[&<>"']/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]))}
function fmt(t){if(!t)return '—';const d=new Date(Number(t));return d.toLocaleString()}
async function api(path,opt){opt=opt||{};opt.headers=Object.assign({'X-Admin-Token':token},opt.headers||{});const r=await fetch('/api/v1/admin'+path,opt);const j=await r.json().catch(()=>({error:'响应解析失败'}));if(!r.ok||!j.ok){throw new Error(j.error||('HTTP '+r.status))}return j}
function saveToken(){token=document.getElementById('token').value.trim();localStorage.setItem('nomi_admin_token',token);enter()}
function logout(){localStorage.removeItem('nomi_admin_token');token='';location.reload()}
async function enter(){document.getElementById('loginErr').textContent='';if(!token){document.getElementById('login').style.display='block';document.getElementById('app').style.display='none';return}try{await api('/stats');document.getElementById('login').style.display='none';document.getElementById('app').style.display='block';await loadAll()}catch(e){document.getElementById('loginErr').textContent=e.message;document.getElementById('login').style.display='block';document.getElementById('app').style.display='none'}}
async function loadAll(){await Promise.all([loadStats(),loadUsers()])}
async function loadStats(){const j=await api('/stats');const s=j.stats;const items=[['用户总数',s.users],['近 7 天新增',s.newUsers7d],['今日注册 / 上限',s.todaySignups+' / '+(s.dailySignupLimit>0?s.dailySignupLimit:'不限')],['今日验证码 / 上限',s.todayCodes+' / '+(s.dailyCodeLimit>0?s.dailyCodeLimit:'不限')],['7 天活跃用户',s.activeUsers7d],['已同步用户',s.syncUsers],['书签总数',s.bookmarksSynced],['同步数据量',(s.syncBytes/1024).toFixed(1)+' KB'],['已禁用用户',s.disabledUsers],['平均语速',s.avgPlaybackSpeed==null?'—':s.avgPlaybackSpeed+'×'],['主题偏好',Object.entries(s.themePrefs||{}).map(([k,v])=>k+':'+v).join(' ')||'—']];
document.getElementById('cards').innerHTML=items.map(x=>'<div class="card"><div class="k">'+esc(x[0])+'</div><div class="v">'+esc(x[1])+'</div></div>').join('')}
async function loadUsers(){const q=encodeURIComponent(document.getElementById('q').value.trim());const j=await api('/users?limit=100&q='+q);document.getElementById('userCount').textContent='共 '+j.total+' 位用户';document.getElementById('rows').innerHTML=j.users.map(u=>'<tr onclick="showUser(\''+esc(u.id)+'\')"><td><b>'+esc(u.nickname||'—')+'</b><div class="muted">'+esc(u.id)+'</div></td><td>'+esc(u.email)+'</td><td>'+(u.disabled?'<span class="tag bad">已禁用</span>':'<span class="tag ok">正常</span>')+'</td><td>'+(u.syncUpdatedAt?'<span class="tag">已同步</span>':'<span class="tag">未同步</span>')+'</td><td>'+esc(fmt(u.createdAt))+'</td><td>'+esc(fmt(u.syncUpdatedAt))+'</td></tr>').join('')}
async function showUser(id){try{const j=await api('/users/'+encodeURIComponent(id));const u=j.user;const prefs=u.prefs||{};const sum=u.syncSummary||{};const d=document.getElementById('detailBody');d.innerHTML='<div class="row" style="justify-content:space-between"><h2 style="margin:0;font-size:17px">'+esc(u.nickname||'未命名')+'</h2><button class="ghost" onclick="closeDetail()">关闭</button></div><div class="muted">'+esc(u.email)+' · '+esc(u.id)+'</div><div class="row"><span class="tag">'+(u.emailVerified?'邮箱已验证':'邮箱未验证')+'</span><span class="tag '+(u.disabled?'bad':'ok')+'">'+(u.disabled?'已禁用':'正常')+'</span><span class="tag">登录会话 '+u.activeSessions+'</span></div><div class="row"><button class="'+(u.disabled?'':'danger')+'" onclick="toggleDisable(\''+esc(u.id)+'\','+(u.disabled?'false':'true')+')">'+(u.disabled?'恢复账号':'禁用账号')+'</button><button class="danger" onclick="delUser(\''+esc(u.id)+'\')">删除用户及云端数据</button></div><p class="muted">注册：'+esc(fmt(u.createdAt))+' · 最近同步：'+esc(fmt(u.syncUpdatedAt))+'</p><h3>同步概况</h3><div class="row"><span class="tag">书籍进度 '+sum.books+'</span><span class="tag">书签 '+sum.bookmarks+'</span><span class="tag">历史 '+sum.history+'</span></div><h3>偏好信息</h3><pre>'+esc(JSON.stringify(prefs,null,2))+'</pre><h3>同步数据</h3><pre>'+esc(JSON.stringify(u.syncData,null,2))+'</pre>';document.getElementById('detail').style.display='flex'}catch(e){alert(e.message)}}
function closeDetail(){document.getElementById('detail').style.display='none'}
async function toggleDisable(id,disabled){if(!confirm(disabled?'禁用该用户并踢下线？':'恢复该用户登录？'))return;try{await api('/users/'+encodeURIComponent(id)+'/disable',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({disabled:disabled})});closeDetail();await loadAll()}catch(e){alert(e.message)}}
async function delUser(id){if(!confirm('确定永久删除该用户及其云端同步数据？此操作无法恢复。'))return;try{await api('/users/'+encodeURIComponent(id),{method:'DELETE'});closeDetail();await loadAll()}catch(e){alert(e.message)}}
enter();
</script></body></html>"""


# ---------------------------------------------------------------------------
# Entry point
# ---------------------------------------------------------------------------


def _configure_logging() -> None:
    level_name = (os.environ.get("NOMI_LOG_LEVEL") or "INFO").strip().upper()
    level = getattr(logging, level_name, logging.INFO)
    if not isinstance(level, int):
        level = logging.INFO
    logging.basicConfig(
        level=level,
        format="%(asctime)s %(levelname)s %(name)s: %(message)s",
        stream=sys.stderr,
    )


def main(argv: list[str] | None = None) -> int:
    _configure_logging()
    try:
        config = Config.from_env()
    except ValueError as exc:
        print(f"配置错误：{exc}", file=sys.stderr)
        return 2
    try:
        server = NomiServer(config)
    except (OSError, sqlite3.Error) as exc:
        print(f"启动失败：{exc}", file=sys.stderr)
        return 1
    host, port = server.server_address[:2]
    logger.info(
        "Nomi account server listening on http://%s:%s (devMode=%s, mailConfigured=%s)",
        host,
        port,
        config.dev_mode,
        server.mailer is not None,
    )
    try:
        server.serve_forever(poll_interval=0.25)
    except KeyboardInterrupt:
        pass
    finally:
        server.server_close()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
