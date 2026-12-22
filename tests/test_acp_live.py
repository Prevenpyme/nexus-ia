"""Prueba real de integración extremo a extremo: FastAPI + Uvicorn + AcpBackend + agy acp (v1.6.1+).

Se ejecuta en una carpeta temporal completamente aislada para no modificar ningún proyecto real.
Activar con NEXUS_IA_RUN_LIVE_ACP_TESTS=1.
"""

from __future__ import annotations

import asyncio
import json
import os
import tempfile
import time
import unittest
from pathlib import Path

import httpx
import websockets

from nexus_bridge.app import create_app
from nexus_bridge.config import AuthorizedProject, BridgeConfig
from tests.live_server_helper import run_test_uvicorn

LIVE_ENABLED = os.environ.get("NEXUS_IA_RUN_LIVE_ACP_TESTS", "0") == "1"
LIVE_TOKEN = "nexus_ia_bridge_live_acp_token_seguro_0123456789abcdef"


@unittest.skipUnless(LIVE_ENABLED, "Establece NEXUS_IA_RUN_LIVE_ACP_TESTS=1 para ejecutar la prueba real con agy acp.")
class TestBridgeLiveAcpIntegration(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self) -> None:
        self._tmp = tempfile.TemporaryDirectory(prefix="nexus_bridge_live_acp_")
        self.root = Path(self._tmp.name).resolve()
        self.proj_dir = self.root / "isolated_workspace"
        self.proj_dir.mkdir()
        (self.proj_dir / "README.txt").write_text(
            "Workspace aislado para prueba real de Nexus IA Bridge.\n", encoding="utf-8"
        )
        self.db_path = self.root / "live_bridge.db"
        self.auth = {"Authorization": f"Bearer {LIVE_TOKEN}"}

    async def asyncTearDown(self) -> None:
        self._tmp.cleanup()

    def _make_config(self) -> BridgeConfig:
        return BridgeConfig(
            api_token=LIVE_TOKEN,
            host="127.0.0.1",
            port=8769,
            backend="acp",
            database_path=self.db_path,
            approval_timeout_seconds=60,
            default_agent_mode="default",
            allowed_projects={
                "iso": AuthorizedProject(id="iso", name="Workspace Aislado", path=self.proj_dir),
            },
        )

    async def _wait_job(self, http: httpx.AsyncClient, job_id: str, timeout: float = 90.0) -> dict:
        deadline = time.monotonic() + timeout
        while time.monotonic() < deadline:
            r = await http.get(f"/api/v1/jobs/{job_id}", headers=self.auth)
            self.assertEqual(r.status_code, 200)
            job = r.json()
            if job["status"] in ("completed", "cancelled", "failed", "interrupted"):
                return job
            await asyncio.sleep(0.25)
        self.fail(f"Timeout esperando trabajo real ACP {job_id}")

    async def test_end_to_end_live_acp_approval_cancel_and_restart_recovery(self) -> None:
        # Fase A: Primera instancia real de Nexus IA Bridge
        async with run_test_uvicorn(create_app(self._make_config())) as (base_http, base_ws):
            async with httpx.AsyncClient(base_url=base_http, timeout=30.0) as http:
                st = (await http.get("/api/v1/status", headers=self.auth)).json()
                self.assertEqual(st["backend_name"], "acp")
                self.assertTrue(st["capabilities"]["interactive_approvals"])

                # 1. Crear conversación real en ACP
                conv = await http.post(
                    "/api/v1/conversations",
                    headers=self.auth,
                    json={"project_id": "iso", "title": "Prueba Live ACP"},
                )
                self.assertEqual(conv.status_code, 201)
                conv_id = conv.json()["id"]

                # 2. Streaming en tiempo real por WebSocket + clave para probar recuperación tras reinicio
                async with websockets.connect(f"{base_ws}/api/v1/ws", additional_headers=self.auth) as ws:
                    ready = json.loads(await asyncio.wait_for(ws.recv(), timeout=5.0))
                    self.assertEqual(ready["type"], "ready")

                    r1 = await http.post(
                        f"/api/v1/conversations/{conv_id}/instructions",
                        headers=self.auth,
                        json={
                            "text": "Recuerda la palabra clave NEXUS_BRIDGE_909 y responde únicamente con esa palabra.",
                            "client_request_id": "live-req-1",
                        },
                    )
                    self.assertEqual(r1.status_code, 202)
                    j1_id = r1.json()["job"]["id"]

                    ws_events: list[str] = []
                    while True:
                        msg = json.loads(await asyncio.wait_for(ws.recv(), timeout=60.0))
                        ev_type = msg["event"]["event_type"]
                        ws_events.append(ev_type)
                        if ev_type == "job_completed":
                            break
                    self.assertIn("text_delta", ws_events)

                j1 = await self._wait_job(http, j1_id)
                self.assertEqual(j1["status"], "completed")
                self.assertIn("NEXUS_BRIDGE_909", j1["response_text"])

                # 3. Autorización interactiva real (run_command -> allow_once)
                r2 = await http.post(
                    f"/api/v1/conversations/{conv_id}/instructions",
                    headers=self.auth,
                    json={
                        "text": "Usa run_command para ejecutar exactamente: echo NEXUS_LIVE_APPROVAL_OK y devuelve la salida.",
                        "client_request_id": "live-req-2",
                    },
                )
                self.assertEqual(r2.status_code, 202)
                j2_id = r2.json()["job"]["id"]

                approval = None
                deadline = time.monotonic() + 60.0
                while time.monotonic() < deadline:
                    apps = (await http.get("/api/v1/approvals?pending_only=true", headers=self.auth)).json()
                    if apps:
                        approval = apps[0]
                        break
                    await asyncio.sleep(0.25)
                self.assertIsNotNone(approval, "No se recibió la solicitud interactiva de permiso desde agy acp")
                self.assertEqual(approval["tool_name"], "run_command")

                dec = await http.post(
                    f"/api/v1/approvals/{approval['id']}/decision",
                    headers=self.auth,
                    json={"decision": "allow_once", "reason": "Prueba live aprobada"},
                )
                self.assertEqual(dec.status_code, 200)
                j2 = await self._wait_job(http, j2_id)
                self.assertEqual(j2["status"], "completed")
                self.assertIn("NEXUS_LIVE_APPROVAL_OK", j2["response_text"])

                # 4. Cancelación real en vuelo
                r3 = await http.post(
                    f"/api/v1/conversations/{conv_id}/instructions",
                    headers=self.auth,
                    json={
                        "text": "Escribe una lista exhaustiva y muy larga numerada del 1 al 400 con una explicación detallada de tres frases por cada número.",
                        "client_request_id": "live-req-3",
                    },
                )
                j3_id = r3.json()["job"]["id"]
                await asyncio.sleep(1.5)
                cancel_r = await http.post(f"/api/v1/jobs/{j3_id}/cancel", headers=self.auth)
                self.assertEqual(cancel_r.status_code, 200)
                j3 = await self._wait_job(http, j3_id)
                self.assertEqual(j3["status"], "cancelled")

        # Fase B: Reiniciar completamente Nexus IA Bridge sobre la misma SQLite y recuperar sesión ACP
        async with run_test_uvicorn(create_app(self._make_config())) as (base_http2, _base_ws2):
            async with httpx.AsyncClient(base_url=base_http2, timeout=30.0) as http2:
                r4 = await http2.post(
                    f"/api/v1/conversations/{conv_id}/instructions",
                    headers=self.auth,
                    json={
                        "text": "¿Cuál era la palabra clave que te pedí recordar al principio? Responde solo esa palabra.",
                        "client_request_id": "live-req-4",
                    },
                )
                self.assertEqual(r4.status_code, 202)
                j4 = await self._wait_job(http2, r4.json()["job"]["id"])
                self.assertEqual(j4["status"], "completed")
                self.assertIn("NEXUS_BRIDGE_909", j4["response_text"])

                hist = (await http2.get(f"/api/v1/conversations/{conv_id}/history", headers=self.auth)).json()
                self.assertGreaterEqual(len(hist["jobs"]), 4)


if __name__ == "__main__":
    unittest.main()
