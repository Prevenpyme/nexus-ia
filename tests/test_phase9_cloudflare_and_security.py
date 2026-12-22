"""Pruebas automáticas de Fase 9: Cloudflare Access JWT (RS256), dispositivos revocables, rate limit y aprobaciones."""

from __future__ import annotations

import base64
import hashlib
import json
import tempfile
import time
import unittest
from pathlib import Path
from typing import Any

from fastapi.testclient import TestClient

from nexus_bridge.app import create_app
from nexus_bridge.backends.base import (
    AgentBackend,
    BackendCapabilities,
    BackendSession,
    PermissionCallback,
    PermissionRequestData,
    StreamCallback,
    TurnResult,
)
from nexus_bridge.cloudflare_auth import _SHA256_ASN1_PREFIX
from nexus_bridge.config import AuthorizedProject, BridgeConfig

TEST_TOKEN = "nexus-phase9-primary-token-0123456789abcdef"


def _b64url(data: bytes) -> str:
    return base64.urlsafe_b64encode(data).rstrip(b"=").decode("ascii")


def _generate_test_rsa_keypair() -> tuple[int, int, int, dict[str, Any]]:
    """Genera un par RSA de 1024 bits determinista (solo para pruebas unitarias RS256 sin dependencias)."""
    # Dos primos seguros de 512 bits (fijos y verificados, uso exclusivo en tests unitarios)
    p = int(
        "d4bcd52406f69b35994b88de5db89682c8157f62d8f33633ee5772f11f87ab22"
        "f8e7d6c5b4a39281706f5e4d3c2b1a09f8e7d6c5b4a39281706f5e4d3c2b1a5b",
        16,
    )
    q = int(
        "e9c5a1b3d7f2468013579bdf2468ace0123456789abcdef0123456789abcdef0"
        "fedcba9876543210fedcba9876543210112233445566778899aabbccddeeff23",
        16,
    )

    def _is_probable_prime(n: int) -> bool:
        if n < 2 or n % 2 == 0:
            return False
        d = n - 1
        s = 0
        while d % 2 == 0:
            d //= 2
            s += 1
        for a in (2, 3, 5, 7, 11, 13, 17, 19, 23):
            x = pow(a, d, n)
            if x == 1 or x == n - 1:
                continue
            for _ in range(s - 1):
                x = pow(x, 2, n)
                if x == n - 1:
                    break
            else:
                return False
        return True

    while not _is_probable_prime(p):
        p += 2
    while not _is_probable_prime(q):
        q += 2

    e = 65537
    n = p * q
    phi = (p - 1) * (q - 1)
    d = pow(e, -1, phi)

    n_bytes = n.to_bytes((n.bit_length() + 7) // 8, "big")
    e_bytes = e.to_bytes((e.bit_length() + 7) // 8, "big")
    jwks = {
        "keys": [
            {
                "kid": "cf-test-key-1",
                "kty": "RSA",
                "alg": "RS256",
                "use": "sig",
                "n": _b64url(n_bytes),
                "e": _b64url(e_bytes),
            }
        ]
    }
    return n, e, d, jwks


_TEST_N, _TEST_E, _TEST_D, _TEST_JWKS = _generate_test_rsa_keypair()


def _sign_rs256_jwt(payload: dict[str, Any], *, kid: str = "cf-test-key-1", alg: str = "RS256") -> str:
    header_b64 = _b64url(json.dumps({"alg": alg, "kid": kid, "typ": "JWT"}, separators=(",", ":")).encode("utf-8"))
    payload_b64 = _b64url(json.dumps(payload, separators=(",", ":")).encode("utf-8"))
    signing_input = f"{header_b64}.{payload_b64}".encode("ascii")
    digest = hashlib.sha256(signing_input).digest()
    k = (_TEST_N.bit_length() + 7) // 8
    t = _SHA256_ASN1_PREFIX + digest
    ps_len = k - len(t) - 3
    em = b"\x00\x01" + (b"\xff" * ps_len) + b"\x00" + t
    sig_int = pow(int.from_bytes(em, "big"), _TEST_D, _TEST_N)
    sig_b64 = _b64url(sig_int.to_bytes(k, "big"))
    return f"{header_b64}.{payload_b64}.{sig_b64}"


class _DummyPhase9Backend(AgentBackend):
    backend_name = "mock-p9"
    provider_name = "antigravity"
    capabilities = BackendCapabilities(
        streaming=True,
        interactive_approvals=True,
        cancellation=True,
        session_persistence=True,
    )

    async def startup(self) -> None:
        return None

    async def shutdown(self) -> None:
        return None

    async def create_session(
        self,
        workspace_path: Path,
        *,
        mode: str = "default",
        model: str | None = None,
        reasoning_effort: str | None = None,
    ) -> BackendSession:
        return BackendSession("sess-p9", "antigravity", workspace_path)

    async def resume_session(self, backend_session_id: str, workspace_path: Path) -> BackendSession:
        return BackendSession(backend_session_id, "antigravity", workspace_path)

    async def send_prompt(
        self,
        backend_session_id: str,
        workspace_path: Path,
        prompt: str,
        *,
        mode: str = "default",
        model: str | None = None,
        reasoning_effort: str | None = None,
        on_event: StreamCallback,
        on_permission: PermissionCallback,
    ) -> TurnResult:
        return TurnResult(backend_session_id=backend_session_id, response_text="OK", stop_reason="end_turn")

    async def cancel_turn(self, backend_session_id: str) -> None:
        return None


class TestPhase9CloudflareAndSecurity(unittest.TestCase):
    def setUp(self) -> None:
        self._tmp_ctx = tempfile.TemporaryDirectory(prefix="nexus_p9_")
        self.tmp_path = Path(self._tmp_ctx.name)
        self.proj_dir = self.tmp_path / "sandbox"
        self.proj_dir.mkdir()
        (self.proj_dir / "main.py").write_text("print('ok')\n", encoding="utf-8")
        (self.proj_dir / ".env").write_text("SECRET_KEY=topsecret123456\n", encoding="utf-8")
        self.headers = {"Authorization": f"Bearer {TEST_TOKEN}"}

    def tearDown(self) -> None:
        self._tmp_ctx.cleanup()

    def _make_app(self, *, cloudflare_enabled: bool = True, allowed_client_ips: tuple[str, ...] = ("100.82.31.119",)):
        cfg = BridgeConfig(
            host="127.0.0.1",
            port=8765,
            backend="acp",
            database_path=self.tmp_path / "bridge_p9.db",
            api_token=TEST_TOKEN,
            allowed_client_ips=allowed_client_ips,
            trust_local_tailscale_proxy=True,
            allowed_tailscale_users=("emilio@example.com",),
            cloudflare_enabled=cloudflare_enabled,
            cloudflare_team_domain="emilio-nexus.cloudflareaccess.com",
            cloudflare_allowed_audiences=("aud-nexus-ia-prod",),
            cloudflare_allowed_service_token_ids=("st-poco-f6",),
            cloudflare_static_jwks=_TEST_JWKS,
            allowed_projects={
                "sandbox": AuthorizedProject(id="sandbox", name="Sandbox P9", path=self.proj_dir)
            },
        )
        return create_app(cfg, backend=_DummyPhase9Backend())

    def test_01_cloudflare_jwt_valid_invalid_expired_and_spoofing(self) -> None:
        app = self._make_app(cloudflare_enabled=True)
        now = int(time.time())
        valid_jwt = _sign_rs256_jwt(
            {
                "iss": "https://emilio-nexus.cloudflareaccess.com",
                "aud": ["aud-nexus-ia-prod"],
                "exp": now + 600,
                "nbf": now - 10,
                "common_name": "st-poco-f6",
            }
        )
        expired_jwt = _sign_rs256_jwt(
            {
                "iss": "https://emilio-nexus.cloudflareaccess.com",
                "aud": ["aud-nexus-ia-prod"],
                "exp": now - 600,
                "common_name": "st-poco-f6",
            }
        )
        wrong_aud_jwt = _sign_rs256_jwt(
            {
                "iss": "https://emilio-nexus.cloudflareaccess.com",
                "aud": ["otra-app"],
                "exp": now + 600,
                "common_name": "st-poco-f6",
            }
        )
        wrong_st_jwt = _sign_rs256_jwt(
            {
                "iss": "https://emilio-nexus.cloudflareaccess.com",
                "aud": ["aud-nexus-ia-prod"],
                "exp": now + 600,
                "common_name": "st-atacante",
            }
        )

        with TestClient(app, client=("127.0.0.1", 50000)) as client:
            # 1. Acceso directo sin cabecera Cloudflare ni Tailscale -> 403
            r_direct = client.get("/api/v1/status", headers=self.headers)
            self.assertEqual(r_direct.status_code, 403)

            # 2. Suplantación de identidad (solo email header sin JWT) -> 403
            r_spoof = client.get(
                "/api/v1/status",
                headers={**self.headers, "Cf-Access-Authenticated-User-Email": "emilio@example.com"},
            )
            self.assertEqual(r_spoof.status_code, 403)

            # 3. JWT caducado, audiencia errónea, Service Token no autorizado, firma alterada -> 403
            for bad in (expired_jwt, wrong_aud_jwt, wrong_st_jwt, valid_jwt[:-4] + "AAAA"):
                rb = client.get("/api/v1/status", headers={**self.headers, "Cf-Access-Jwt-Assertion": bad})
                self.assertEqual(rb.status_code, 403)

            # 4. JWT válido -> 200 y transport_detected == "cloudflare"
            r_ok = client.get(
                "/api/v1/status",
                headers={
                    **self.headers,
                    "Cf-Access-Jwt-Assertion": valid_jwt,
                    "CF-Connecting-IP": "88.12.34.56",
                },
            )
            self.assertEqual(r_ok.status_code, 200)
            self.assertEqual(r_ok.json()["transport_detected"], "cloudflare")
            self.assertTrue(r_ok.json()["cloudflare_enabled"])

            # 5. Separación de transportes: Tailscale Serve sigue funcionando en paralelo
            r_ts = client.get(
                "/api/v1/status",
                headers={
                    **self.headers,
                    "X-Forwarded-For": "100.82.31.119",
                    "Tailscale-User-Login": "emilio@example.com",
                },
            )
            self.assertEqual(r_ts.status_code, 200)
            self.assertEqual(r_ts.json()["transport_detected"], "tailscale")

    def test_02_single_use_provisioning_device_tokens_and_revocation(self) -> None:
        app = self._make_app(cloudflare_enabled=False, allowed_client_ips=())
        with TestClient(app, client=("127.0.0.1", 50000)) as client:
            # 1. Generar código de aprovisionamiento de un solo uso
            cr = client.post(
                "/api/v1/devices/provisioning-code",
                json={"device_name": "Poco F6 Test", "allowed_transport": "cloudflare", "ttl_seconds": 300},
                headers=self.headers,
            )
            self.assertEqual(cr.status_code, 201)
            code = cr.json()["provisioning_code"]
            self.assertIn("nexus_ia_provision_v1", cr.json()["qr_payload"])

            # 2. Canjear código -> entrega token individual
            red = client.post("/api/v1/devices/provision/redeem", json={"provisioning_code": code})
            self.assertEqual(red.status_code, 201)
            dev_id = red.json()["device"]["id"]
            dev_token = red.json()["device_token"]
            dev_headers = {"Authorization": f"Bearer {dev_token}"}

            # 3. Reintentar el mismo código (un solo uso) -> 401
            red2 = client.post("/api/v1/devices/provision/redeem", json={"provisioning_code": code})
            self.assertEqual(red2.status_code, 401)

            # 4. Token individual funciona en REST y WebSocket
            self.assertEqual(client.get("/api/v1/status", headers=dev_headers).status_code, 200)
            with client.websocket_connect("/api/v1/ws", headers=dev_headers) as ws:
                ready = ws.receive_json()
                self.assertEqual(ready["type"], "ready")

            # 5. Revocar dispositivo -> corte inmediato en REST (401)
            rev = client.post(f"/api/v1/devices/{dev_id}/revoke", headers=self.headers)
            self.assertEqual(rev.status_code, 200)
            self.assertFalse(rev.json()["active"])
            self.assertEqual(client.get("/api/v1/status", headers=dev_headers).status_code, 401)

    def test_03_rate_limit_blocks_brute_force_auth(self) -> None:
        app = self._make_app(cloudflare_enabled=False, allowed_client_ips=())
        with TestClient(app, client=("127.0.0.1", 50000)) as client:
            bad_headers = {"Authorization": "Bearer wrong-token-000000000000000000000000"}
            for _ in range(10):
                r = client.get("/api/v1/status", headers=bad_headers)
                self.assertEqual(r.status_code, 401)
            # El intento 11 debe devolver 429 Too Many Requests
            r_locked = client.get("/api/v1/status", headers=bad_headers)
            self.assertEqual(r_locked.status_code, 429)

    def test_04_hardened_read_and_edit_policy_blocks_commands_secrets_and_escapes(self) -> None:
        app = self._make_app(cloudflare_enabled=False, allowed_client_ips=())
        orch = app.state.orchestrator
        # Permitido: lectura/edición dentro del proyecto sobre archivo normal
        ok_read = PermissionRequestData(
            tool_call_id="tc-1",
            tool_name="read_file",
            tool_kind="read",
            title="Leer main.py",
            args={"Path": str(self.proj_dir / "main.py")},
        )
        self.assertTrue(orch._is_safe_read_or_edit_request(self.proj_dir, ok_read))

        # Bloqueado: comando arbitrario
        bad_cmd = PermissionRequestData(
            tool_call_id="tc-2",
            tool_name="run_command",
            tool_kind="execute",
            title="Ejecutar shell",
            args={"CommandLine": "whoami"},
        )
        self.assertFalse(orch._is_safe_read_or_edit_request(self.proj_dir, bad_cmd))

        # Bloqueado: archivo sensible (.env)
        bad_env = PermissionRequestData(
            tool_call_id="tc-3",
            tool_name="read_file",
            tool_kind="read",
            title="Leer .env",
            args={"Path": str(self.proj_dir / ".env")},
        )
        self.assertFalse(orch._is_safe_read_or_edit_request(self.proj_dir, bad_env))

        # Bloqueado: escape fuera del proyecto autorizado
        bad_escape = PermissionRequestData(
            tool_call_id="tc-4",
            tool_name="read_file",
            tool_kind="read",
            title="Leer fuera",
            args={"Path": str(self.tmp_path / "otro.txt")},
        )
        self.assertFalse(orch._is_safe_read_or_edit_request(self.proj_dir, bad_escape))

        # Bloqueado: edición de .agents/hooks.json
        bad_hook = PermissionRequestData(
            tool_call_id="tc-5",
            tool_name="write_file",
            tool_kind="edit",
            title="Editar hook",
            args={"Path": str(self.proj_dir / ".agents" / "hooks.json")},
        )
        self.assertFalse(orch._is_safe_read_or_edit_request(self.proj_dir, bad_hook))


if __name__ == "__main__":
    unittest.main()
