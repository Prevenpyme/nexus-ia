"""Pruebas específicas de la Fase 3: restricción por IP cliente, interfaz web provisional,
cabeceras de seguridad, estado de Antigravity y filtrado de tokens en registros."""

from __future__ import annotations

import logging
import tempfile
import unittest
from pathlib import Path

import httpx
import websockets

from nexus_bridge.app import create_app
from nexus_bridge.config import AuthorizedProject, BridgeConfig
from nexus_bridge.main import _RedactingFilter
from tests.fake_backend import FakeAgentBackend
from tests.live_server_helper import run_test_uvicorn

PHASE3_TOKEN = "nexus_ia_fase3_token_seguro_para_pruebas_remotas_9876543210"


class TestPhase3RemoteAndWebUI(unittest.IsolatedAsyncioTestCase):
    def test_allowed_client_ips_validation(self) -> None:
        # Rechaza comodines e IPs públicas
        for bad in ("0.0.0.0", "::", "*", "8.8.8.8", "1.1.1.1"):
            with self.assertRaises(ValueError):
                BridgeConfig(api_token=PHASE3_TOKEN, allowed_client_ips=(bad,))

        # Acepta IPs privadas Tailscale CGNAT (100.64.0.0/10) y loopback
        cfg = BridgeConfig(
            api_token=PHASE3_TOKEN,
            host="100.88.12.34",
            allow_non_loopback=True,
            allowed_client_ips=("100.88.12.99", "127.0.0.1"),
        )
        self.assertEqual(cfg.allowed_client_ips, ("100.88.12.99", "127.0.0.1"))

    def test_logging_redacting_filter_strips_tokens(self) -> None:
        filt = _RedactingFilter()
        rec = logging.LogRecord(
            name="test",
            level=logging.INFO,
            pathname=__file__,
            lineno=1,
            msg="Header Authorization: Bearer %s y password=secreto123",
            args=(PHASE3_TOKEN,),
            exc_info=None,
        )
        filt.filter(rec)
        formatted = rec.getMessage()
        self.assertNotIn("secreto123", formatted)
        # También redacta tokens embebidos directamente en msg
        rec2 = logging.LogRecord(
            name="test",
            level=logging.INFO,
            pathname=__file__,
            lineno=1,
            msg=f"Bearer {PHASE3_TOKEN}",
            args=(),
            exc_info=None,
        )
        filt.filter(rec2)
        self.assertNotIn(PHASE3_TOKEN, rec2.getMessage())

    async def test_unauthorized_client_ip_blocked_on_http_and_ws(self) -> None:
        with tempfile.TemporaryDirectory(prefix="nexus_p3_deny_") as tmp:
            root = Path(tmp).resolve()
            proj = root / "sandbox"
            proj.mkdir()
            # Solo autorizamos una IP distinta a 127.0.0.1 -> cualquier llamada local debe recibir 403 / 4403
            cfg = BridgeConfig(
                api_token=PHASE3_TOKEN,
                host="127.0.0.1",
                database_path=root / "deny.db",
                allowed_client_ips=("100.64.0.200",),
                allowed_projects={"sb": AuthorizedProject(id="sb", name="Sandbox", path=proj)},
            )
            app = create_app(cfg, backend=FakeAgentBackend())
            async with run_test_uvicorn(app) as (base_http, base_ws):
                async with httpx.AsyncClient(base_url=base_http, timeout=10.0) as http:
                    # Incluso con token válido, la IP no autorizada es bloqueada con 403
                    headers = {"Authorization": f"Bearer {PHASE3_TOKEN}"}
                    self.assertEqual((await http.get("/", headers=headers)).status_code, 403)
                    self.assertEqual((await http.get("/health")).status_code, 403)
                    self.assertEqual((await http.get("/api/v1/status", headers=headers)).status_code, 403)

                # WebSocket también se cierra con código 4403
                async with websockets.connect(f"{base_ws}/api/v1/ws", additional_headers=headers) as ws:
                    with self.assertRaises(websockets.exceptions.ConnectionClosed) as ctx:
                        await ws.recv()
                    self.assertEqual(ctx.exception.code, 4403)

                # Verificar que el bloqueo quedó auditado
                audit_rows = await app.state.orchestrator.list_audit(limit=20)
                types = {r["event_type"] for r in audit_rows}
                self.assertIn("client_ip_denied", types)
                self.assertIn("ws_client_ip_denied", types)

    async def test_provisional_web_ui_security_headers_and_no_credentials(self) -> None:
        with tempfile.TemporaryDirectory(prefix="nexus_p3_ui_") as tmp:
            root = Path(tmp).resolve()
            proj = root / "sandbox"
            proj.mkdir()
            cfg = BridgeConfig(
                api_token=PHASE3_TOKEN,
                host="127.0.0.1",
                database_path=root / "ui.db",
                allowed_client_ips=("127.0.0.1",),
                enable_web_ui=True,
                allowed_projects={"sb": AuthorizedProject(id="sb", name="Sandbox", path=proj)},
            )
            app = create_app(cfg, backend=FakeAgentBackend())
            async with run_test_uvicorn(app) as (base_http, _base_ws):
                async with httpx.AsyncClient(base_url=base_http, timeout=10.0) as http:
                    r = await http.get("/")
                    self.assertEqual(r.status_code, 200)
                    html = r.text
                    # Elementos funcionales obligatorios de la interfaz provisional
                    for expected in ("Nexus IA", "Windows", "Antigravity", "Autorizar", "Rechazar", "Cancelar", "Enviar"):
                        self.assertIn(expected, html)
                    # Nunca incluye el token ni credenciales en HTML
                    self.assertNotIn(PHASE3_TOKEN, html)
                    # Cabeceras de seguridad obligatorias
                    self.assertEqual(r.headers.get("x-frame-options"), "DENY")
                    self.assertEqual(r.headers.get("x-content-type-options"), "nosniff")
                    self.assertEqual(r.headers.get("referrer-policy"), "no-referrer")
                    self.assertEqual(r.headers.get("cache-control"), "no-store")
                    self.assertIn("default-src 'self'", r.headers.get("content-security-policy", ""))

                    # Status expone indicadores de Antigravity y restricción de acceso remoto
                    st = await http.get("/api/v1/status", headers={"Authorization": f"Bearer {PHASE3_TOKEN}"})
                    self.assertEqual(st.status_code, 200)
                    body = st.json()
                    self.assertTrue(body["antigravity_connected"])
                    self.assertTrue(body["remote_access_restricted"])
                    self.assertEqual(body["bind_host"], "127.0.0.1")

    async def test_web_ui_can_be_disabled(self) -> None:
        with tempfile.TemporaryDirectory(prefix="nexus_p3_noui_") as tmp:
            root = Path(tmp).resolve()
            cfg = BridgeConfig(
                api_token=PHASE3_TOKEN,
                host="127.0.0.1",
                database_path=root / "noui.db",
                enable_web_ui=False,
            )
            app = create_app(cfg, backend=FakeAgentBackend())
            async with run_test_uvicorn(app) as (base_http, _base_ws):
                async with httpx.AsyncClient(base_url=base_http, timeout=10.0) as http:
                    self.assertEqual((await http.get("/")).status_code, 404)
                    self.assertEqual((await http.get("/ui")).status_code, 404)

    async def test_tailscale_proxy_headers_anti_spoofing(self) -> None:
        with tempfile.TemporaryDirectory(prefix="nexus_p5_proxy_") as tmp:
            root = Path(tmp).resolve()
            # 1) Sin trust_local_tailscale_proxy: X-Forwarded-For se ignora completamente -> 403
            cfg_no_trust = BridgeConfig(
                api_token=PHASE3_TOKEN,
                host="127.0.0.1",
                database_path=root / "notrust.db",
                allowed_client_ips=("100.82.31.119",),
                trust_local_tailscale_proxy=False,
            )
            async with run_test_uvicorn(create_app(cfg_no_trust, backend=FakeAgentBackend())) as (base_http, _):
                async with httpx.AsyncClient(base_url=base_http, timeout=10.0) as http:
                    r = await http.get(
                        "/health",
                        headers={
                            "X-Forwarded-For": "100.82.31.119",
                            "Tailscale-User-Login": "emilio@example.com",
                        },
                    )
                    self.assertEqual(r.status_code, 403)

            # 2) Con trust_local_tailscale_proxy=True desde loopback:
            #    valida usuario Tailscale + ÚLTIMA IP de X-Forwarded-For (anti-spoofing)
            cfg_trust = BridgeConfig(
                api_token=PHASE3_TOKEN,
                host="127.0.0.1",
                database_path=root / "trust.db",
                allowed_client_ips=("100.82.31.119",),
                trust_local_tailscale_proxy=True,
                allowed_tailscale_users=("emilio@example.com",),
            )
            async with run_test_uvicorn(create_app(cfg_trust, backend=FakeAgentBackend())) as (base_http, _):
                async with httpx.AsyncClient(base_url=base_http, timeout=10.0) as http:
                    # Intento de suplantación poniendo la IP buena primero y otra al final -> 403
                    r_spoof = await http.get(
                        "/health",
                        headers={
                            "X-Forwarded-For": "100.82.31.119, 100.99.99.99",
                            "Tailscale-User-Login": "emilio@example.com",
                        },
                    )
                    self.assertEqual(r_spoof.status_code, 403)

                    # Usuario Tailscale distinto -> 403
                    r_bad_user = await http.get(
                        "/health",
                        headers={
                            "X-Forwarded-For": "100.82.31.119",
                            "Tailscale-User-Login": "intruso@example.com",
                        },
                    )
                    self.assertEqual(r_bad_user.status_code, 403)

                    # Usuario + IP real Tailscale correctos -> 200
                    r_ok = await http.get(
                        "/health",
                        headers={
                            "X-Forwarded-For": "100.82.31.119",
                            "Tailscale-User-Login": "emilio@example.com",
                        },
                    )
                    self.assertEqual(r_ok.status_code, 200)


if __name__ == "__main__":
    unittest.main()
