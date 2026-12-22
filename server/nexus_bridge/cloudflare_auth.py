"""Validación criptográfica de Cloudflare Zero Trust Access JWT (RS256/JWKS) y rate limiting (Fase 9).

Garantías de seguridad:
- Sin dependencias externas nuevas: verifica firma RSASSA-PKCS1-v1_5 (RS256, RFC 8017) con Python stdlib.
- Valida obligatoriamente: algoritmo (`RS256`), firma contra JWKS oficial de Cloudflare (`kid`),
  emisor (`iss`), audiencia (`aud`), caducidad (`exp`) y `nbf`.
- Jamás confía en cabeceras de identidad (`Cf-Access-Authenticated-User-Email`, `CF-Connecting-IP`)
  si no vienen acompañadas de un JWT criptográficamente verificado.
- Incluye limitador de intentos fallidos (`AuthRateLimiter`) contra fuerza bruta (HTTP 429).
"""

from __future__ import annotations

import base64
import hashlib
import hmac
import json
import time
import urllib.request
from collections import deque
from dataclasses import dataclass
from typing import Any

# Prefijo ASN.1 DigestInfo para SHA-256 según RFC 8017 §9.2
_SHA256_ASN1_PREFIX = bytes.fromhex("3031300d060960864801650304020105000420")


class CloudflareAuthError(Exception):
    """Error de verificación de identidad o JWT de Cloudflare Access."""


@dataclass(frozen=True)
class VerifiedCloudflareIdentity:
    subject: str
    email: str | None
    common_name: str | None
    issuer: str
    audiences: tuple[str, ...]
    expires_at: int


def _b64url_decode(segment: str) -> bytes:
    rem = len(segment) % 4
    if rem:
        segment += "=" * (4 - rem)
    return base64.urlsafe_b64decode(segment.encode("ascii"))


def _verify_rs256_signature(signing_input: bytes, signature: bytes, jwk: dict[str, Any]) -> bool:
    """Verifica firma RS256 (RSASSA-PKCS1-v1_5 con SHA-256) frente a una clave pública JWK RSA."""
    if jwk.get("kty") != "RSA":
        return False
    n_b64 = jwk.get("n")
    e_b64 = jwk.get("e")
    if not isinstance(n_b64, str) or not isinstance(e_b64, str):
        return False
    try:
        n_bytes = _b64url_decode(n_b64)
        e_bytes = _b64url_decode(e_b64)
        n = int.from_bytes(n_bytes, "big")
        e = int.from_bytes(e_bytes, "big")
        k = (n.bit_length() + 7) // 8
        if len(signature) != k or k < 128:
            return False
        s = int.from_bytes(signature, "big")
        if s >= n:
            return False
        m = pow(s, e, n)
        em = m.to_bytes(k, "big")
    except Exception:
        return False

    digest = hashlib.sha256(signing_input).digest()
    t = _SHA256_ASN1_PREFIX + digest
    ps_len = k - len(t) - 3
    if ps_len < 8:
        return False
    expected_em = b"\x00\x01" + (b"\xff" * ps_len) + b"\x00" + t
    return hmac.compare_digest(em, expected_em)


class CloudflareAccessVerifier:
    """Validador de JWTs `Cf-Access-Jwt-Assertion` con caché JWKS y verificación estricta."""

    def __init__(
        self,
        *,
        team_domain: str,
        allowed_audiences: tuple[str, ...],
        allowed_emails: tuple[str, ...] = (),
        allowed_service_token_ids: tuple[str, ...] = (),
        jwks_url: str | None = None,
        static_jwks: dict[str, Any] | None = None,
        jwks_cache_ttl_seconds: int = 3600,
    ) -> None:
        clean_domain = team_domain.strip().rstrip("/")
        if clean_domain and not clean_domain.startswith("https://"):
            clean_domain = f"https://{clean_domain}"
        self.team_domain = clean_domain
        self.expected_issuer = clean_domain
        self.allowed_audiences = tuple(a.strip() for a in allowed_audiences if a.strip())
        self.allowed_emails = tuple(e.strip().lower() for e in allowed_emails if e.strip())
        self.allowed_service_token_ids = tuple(s.strip() for s in allowed_service_token_ids if s.strip())
        self.jwks_url = (jwks_url or (f"{clean_domain}/cdn-cgi/access/certs" if clean_domain else "")).strip()
        self._static_jwks = static_jwks
        self._cache_ttl = jwks_cache_ttl_seconds
        self._cached_keys: list[dict[str, Any]] = []
        self._cached_at: float = 0.0

    def _load_jwks(self, *, force_refresh: bool = False) -> list[dict[str, Any]]:
        if self._static_jwks is not None:
            keys = self._static_jwks.get("keys")
            return keys if isinstance(keys, list) else []

        now = time.monotonic()
        if not force_refresh and self._cached_keys and (now - self._cached_at) < self._cache_ttl:
            return self._cached_keys

        if not self.jwks_url.startswith("https://"):
            raise CloudflareAuthError("URL JWKS de Cloudflare Access no configurada o insegura.")

        req = urllib.request.Request(self.jwks_url, headers={"Accept": "application/json", "User-Agent": "NexusIA-Bridge/0.9"})
        try:
            with urllib.request.urlopen(req, timeout=8) as resp:
                data = json.loads(resp.read().decode("utf-8"))
        except Exception as exc:
            raise CloudflareAuthError(f"No se pudieron obtener claves públicas JWKS de Cloudflare: {exc}") from exc

        keys = data.get("keys") if isinstance(data, dict) else None
        if not isinstance(keys, list) or not keys:
            raise CloudflareAuthError("Respuesta JWKS de Cloudflare vacía o inválida.")
        self._cached_keys = [k for k in keys if isinstance(k, dict)]
        self._cached_at = now
        return self._cached_keys

    def verify_jwt(self, token: str, *, now_epoch: int | None = None) -> VerifiedCloudflareIdentity:
        if not token or token.count(".") != 2:
            raise CloudflareAuthError("JWT de Cloudflare Access ausente o malformado.")
        if not self.expected_issuer or not self.allowed_audiences:
            raise CloudflareAuthError("Verificador Cloudflare Access incompleto (falta team_domain o audience).")

        header_b64, payload_b64, sig_b64 = token.split(".")
        try:
            header = json.loads(_b64url_decode(header_b64).decode("utf-8"))
            payload = json.loads(_b64url_decode(payload_b64).decode("utf-8"))
            signature = _b64url_decode(sig_b64)
        except Exception as exc:
            raise CloudflareAuthError("No se pudo decodificar el JWT de Cloudflare Access.") from exc

        if not isinstance(header, dict) or not isinstance(payload, dict):
            raise CloudflareAuthError("Estructura JSON inválida en JWT de Cloudflare Access.")

        alg = str(header.get("alg") or "")
        if alg != "RS256":
            raise CloudflareAuthError(f"Algoritmo JWT no permitido: {alg!r} (se requiere RS256).")

        kid = str(header.get("kid") or "")
        keys = self._load_jwks(force_refresh=False)
        candidates = [k for k in keys if not kid or k.get("kid") == kid]
        if not candidates and self._static_jwks is None:
            keys = self._load_jwks(force_refresh=True)
            candidates = [k for k in keys if not kid or k.get("kid") == kid]
        if not candidates:
            raise CloudflareAuthError("Clave pública (kid) del JWT no encontrada en JWKS de Cloudflare.")

        signing_input = f"{header_b64}.{payload_b64}".encode("ascii")
        if not any(_verify_rs256_signature(signing_input, signature, jwk) for jwk in candidates):
            raise CloudflareAuthError("Firma criptográfica RS256 del JWT de Cloudflare inválida.")

        # Validar emisor (iss)
        iss = str(payload.get("iss") or "").rstrip("/")
        if iss != self.expected_issuer:
            raise CloudflareAuthError(f"Emisor JWT no autorizado: {iss!r}.")

        # Validar audiencia (aud puede ser str o list[str])
        raw_aud = payload.get("aud")
        aud_list: list[str]
        if isinstance(raw_aud, str):
            aud_list = [raw_aud]
        elif isinstance(raw_aud, list):
            aud_list = [str(a) for a in raw_aud]
        else:
            aud_list = []
        if not any(a in self.allowed_audiences for a in aud_list):
            raise CloudflareAuthError("Audiencia (aud) del JWT no autorizada para esta aplicación.")

        # Validar ventana temporal (exp y nbf)
        now = int(now_epoch if now_epoch is not None else time.time())
        try:
            exp = int(payload.get("exp"))
        except Exception as exc:
            raise CloudflareAuthError("El JWT carece de fecha de caducidad (exp) válida.") from exc
        if exp < now - 30:
            raise CloudflareAuthError("El JWT de Cloudflare Access ha caducado.")

        if payload.get("nbf") is not None:
            try:
                nbf = int(payload["nbf"])
                if nbf > now + 30:
                    raise CloudflareAuthError("El JWT de Cloudflare Access todavía no es válido (nbf).")
            except CloudflareAuthError:
                raise
            except Exception as exc:
                raise CloudflareAuthError("Campo nbf inválido en JWT.") from exc

        # Validar identidad (email o common_name de Service Token) si hay lista explícita
        email = str(payload.get("email") or "").strip().lower() or None
        common_name = str(payload.get("common_name") or "").strip() or None
        sub = str(payload.get("sub") or common_name or email or "").strip()

        if self.allowed_emails or self.allowed_service_token_ids:
            email_ok = bool(email and email in self.allowed_emails)
            st_ok = bool(common_name and common_name in self.allowed_service_token_ids)
            if not (email_ok or st_ok):
                raise CloudflareAuthError("Identidad o Service Token de Cloudflare no autorizado en la lista permitida.")

        return VerifiedCloudflareIdentity(
            subject=sub or "cloudflare-verified",
            email=email,
            common_name=common_name,
            issuer=iss,
            audiences=tuple(aud_list),
            expires_at=exp,
        )


class AuthRateLimiter:
    """Protección deslizante contra fuerza bruta de autenticación por clave cliente."""

    def __init__(self, *, max_failures: int = 10, window_seconds: int = 60, lockout_seconds: int = 120) -> None:
        self.max_failures = max_failures
        self.window_seconds = window_seconds
        self.lockout_seconds = lockout_seconds
        self._failures: dict[str, deque[float]] = {}
        self._locked_until: dict[str, float] = {}

    def is_blocked(self, key: str, *, now: float | None = None) -> tuple[bool, int]:
        ts = now if now is not None else time.monotonic()
        until = self._locked_until.get(key, 0.0)
        if until > ts:
            return True, max(1, int(until - ts))
        return False, 0

    def record_failure(self, key: str, *, now: float | None = None) -> tuple[bool, int]:
        ts = now if now is not None else time.monotonic()
        dq = self._failures.setdefault(key, deque())
        cutoff = ts - self.window_seconds
        while dq and dq[0] < cutoff:
            dq.popleft()
        dq.append(ts)
        if len(dq) >= self.max_failures:
            self._locked_until[key] = ts + self.lockout_seconds
            dq.clear()
            return True, self.lockout_seconds
        return False, 0

    def record_success(self, key: str) -> None:
        self._failures.pop(key, None)
        self._locked_until.pop(key, None)
