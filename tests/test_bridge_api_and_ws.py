"""Pruebas completas de integración REST + WebSocket real + SQLite + Seguridad de Nexus IA Bridge."""

from __future__ import annotations

import asyncio
import json
import tempfile
import time
import unittest
from pathlib import Path

import httpx
import websockets

from nexus_bridge.app import create_app
from nexus_bridge.config import AuthorizedProject, BridgeConfig
from tests.fake_backend import FakeAgentBackend
from tests.live_server_helper import run_test_uvicorn

TEST_TOKEN = "nexus_ia_bridge_test_token_ultra_seguro_0123456789abcdef"


class TestBridgeApiAndWebSockets(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self) -> None:
        self._tmp = tempfile.TemporaryDirectory(prefix="nexus_bridge_test_")
        self.root = Path(self._tmp.name).resolve()
        self.proj_a = self.root / "proyecto_a"
        self.proj_a_sub = self.proj_a / "modulo_interno"
        self.proj_b = self.root / "proyecto_b"
        self.proj_a.mkdir()
        self.proj_a_sub.mkdir()
        self.proj_b.mkdir()

        self.db_path = self.root / "bridge_test.db"
        self.backend = FakeAgentBackend()
        self.config = BridgeConfig(
            api_token=TEST_TOKEN,
            host="127.0.0.1",
            port=8765,
            backend="acp",
            database_path=self.db_path,
            approval_timeout_seconds=5,
            allowed_projects={
                "proj-a": AuthorizedProject(id="proj-a", name="Proyecto A", path=self.proj_a),
                "proj-a-sub": AuthorizedProject(id="proj-a-sub", name="Submódulo A", path=self.proj_a_sub),
                "proj-b": AuthorizedProject(id="proj-b", name="Proyecto B", path=self.proj_b),
            },
        )
        self.app = create_app(self.config, backend=self.backend)
        self._server_cm = run_test_uvicorn(self.app)
        self.base_http, self.base_ws = await self._server_cm.__aenter__()
        self.auth_headers = {"Authorization": f"Bearer {TEST_TOKEN}"}
        self.http = httpx.AsyncClient(base_url=self.base_http, timeout=15.0)

    async def asyncTearDown(self) -> None:
        await self.http.aclose()
        await self._server_cm.__aexit__(None, None, None)
        self._tmp.cleanup()

    async def _wait_job_terminal(self, job_id: str, timeout: float = 10.0) -> dict:
        deadline = time.monotonic() + timeout
        while time.monotonic() < deadline:
            r = await self.http.get(f"/api/v1/jobs/{job_id}", headers=self.auth_headers)
            self.assertEqual(r.status_code, 200)
            job = r.json()
            if job["status"] in ("completed", "cancelled", "failed", "interrupted"):
                return job
            await asyncio.sleep(0.05)
        self.fail(f"Timeout esperando fin del trabajo {job_id}")

    async def test_auth_and_project_authorization(self) -> None:
        h = await self.http.get("/health")
        self.assertEqual(h.status_code, 200)
        self.assertEqual(h.json()["service"], "Nexus IA Bridge")

        # Sin token -> 401
        self.assertEqual((await self.http.get("/api/v1/status")).status_code, 401)
        # Token incorrecto -> 401
        self.assertEqual(
            (await self.http.get("/api/v1/status", headers={"Authorization": "Bearer token_invalido"})).status_code,
            401,
        )

        # Con token correcto -> 200
        st = await self.http.get("/api/v1/status", headers=self.auth_headers)
        self.assertEqual(st.status_code, 200)
        self.assertEqual(st.json()["authorized_projects_count"], 3)

        # Proyecto no autorizado -> 403
        r_forbid = await self.http.post(
            "/api/v1/conversations",
            headers=self.auth_headers,
            json={"project_id": "carpeta-prohibida"},
        )
        self.assertEqual(r_forbid.status_code, 403)

        # Auditoría registra los fallos y nunca filtra tokens
        aud = await self.http.get("/api/v1/audit", headers=self.auth_headers)
        self.assertEqual(aud.status_code, 200)
        self.assertNotIn(TEST_TOKEN, aud.text)
        self.assertNotIn("token_invalido", aud.text)
        event_types = {e["event_type"] for e in aud.json()}
        self.assertIn("auth_failed", event_types)
        self.assertIn("project_access_denied", event_types)

    async def test_conversation_instruction_streaming_idempotency_and_history(self) -> None:
        c = await self.http.post(
            "/api/v1/conversations",
            headers=self.auth_headers,
            json={"project_id": "proj-a", "title": "Prueba inicial"},
        )
        self.assertEqual(c.status_code, 201)
        conv_id = c.json()["id"]

        # WebSocket autenticado por primer frame JSON (sin exponer token en URL)
        async with websockets.connect(f"{self.base_ws}/api/v1/ws") as ws:
            await ws.send(json.dumps({"type": "auth", "token": TEST_TOKEN, "conversation_id": conv_id}))
            ready = json.loads(await asyncio.wait_for(ws.recv(), timeout=5.0))
            self.assertEqual(ready["type"], "ready")

            r1 = await self.http.post(
                f"/api/v1/conversations/{conv_id}/instructions",
                headers=self.auth_headers,
                json={"text": "Hola Nexus IA", "client_request_id": "req-uuid-001", "input_source": "voice"},
            )
            self.assertEqual(r1.status_code, 202)
            self.assertFalse(r1.json()["deduplicated"])
            job_id = r1.json()["job"]["id"]

            # Reenvío duplicado con mismo client_request_id -> deduplicado, NO vuelve a ejecutar
            r2 = await self.http.post(
                f"/api/v1/conversations/{conv_id}/instructions",
                headers=self.auth_headers,
                json={"text": "Hola Nexus IA", "client_request_id": "req-uuid-001", "input_source": "voice"},
            )
            self.assertEqual(r2.status_code, 202)
            self.assertTrue(r2.json()["deduplicated"])
            self.assertEqual(r2.json()["job"]["id"], job_id)

            seen_types: list[str] = []
            while True:
                msg = json.loads(await asyncio.wait_for(ws.recv(), timeout=5.0))
                self.assertEqual(msg["type"], "event")
                ev = msg["event"]
                seen_types.append(ev["event_type"])
                if ev["event_type"] == "job_completed":
                    break

            self.assertIn("job_started", seen_types)
            self.assertIn("text_delta", seen_types)
            self.assertIn("job_completed", seen_types)

        self.assertEqual(len(self.backend.prompt_calls), 1)

        hist = await self.http.get(f"/api/v1/conversations/{conv_id}/history", headers=self.auth_headers)
        self.assertEqual(hist.status_code, 200)
        data = hist.json()
        self.assertEqual(len(data["messages"]), 2)
        self.assertEqual(data["messages"][0]["role"], "user")
        self.assertEqual(data["messages"][0]["input_source"], "voice")
        self.assertEqual(data["messages"][1]["role"], "assistant")
        self.assertIn("Hola Nexus IA", data["messages"][1]["content"])

    async def test_interactive_approval_allow_reject_and_no_global_autoapprove(self) -> None:
        conv_id = (
            await self.http.post(
                "/api/v1/conversations", headers=self.auth_headers, json={"project_id": "proj-a"}
            )
        ).json()["id"]

        # 1) Aprobar una vez (allow_once)
        r = await self.http.post(
            f"/api/v1/conversations/{conv_id}/instructions",
            headers=self.auth_headers,
            json={"text": "[ASK_PERMISSION] ejecuta comando"},
        )
        job_id = r.json()["job"]["id"]

        approval = None
        for _ in range(40):
            apps = (await self.http.get("/api/v1/approvals?pending_only=true", headers=self.auth_headers)).json()
            if apps:
                approval = apps[0]
                break
            await asyncio.sleep(0.05)
        self.assertIsNotNone(approval)
        self.assertEqual(approval["args"]["api_token"], "[REDACTED]")

        # Decisión insegura allow_always rechazada (422)
        bad_dec = await self.http.post(
            f"/api/v1/approvals/{approval['id']}/decision",
            headers=self.auth_headers,
            json={"decision": "allow_always"},
        )
        self.assertEqual(bad_dec.status_code, 422)

        dec = await self.http.post(
            f"/api/v1/approvals/{approval['id']}/decision",
            headers=self.auth_headers,
            json={"decision": "allow_once", "reason": "Autorizado desde móvil"},
        )
        self.assertEqual(dec.status_code, 200)
        self.assertEqual(dec.json()["status"], "approved")

        done_job = await self._wait_job_terminal(job_id)
        self.assertEqual(done_job["status"], "completed")
        self.assertIn("Comando ejecutado tras autorización", done_job["response_text"])

        # 2) Rechazar explícitamente (reject)
        r2 = await self.http.post(
            f"/api/v1/conversations/{conv_id}/instructions",
            headers=self.auth_headers,
            json={"text": "[ASK_PERMISSION] rechazar este"},
        )
        job2_id = r2.json()["job"]["id"]
        approval2 = None
        for _ in range(40):
            apps = (await self.http.get("/api/v1/approvals?pending_only=true", headers=self.auth_headers)).json()
            if apps:
                approval2 = apps[0]
                break
            await asyncio.sleep(0.05)
        self.assertIsNotNone(approval2)

        dec2 = await self.http.post(
            f"/api/v1/approvals/{approval2['id']}/decision",
            headers=self.auth_headers,
            json={"decision": "reject", "reason": "No autorizado"},
        )
        self.assertEqual(dec2.status_code, 200)
        self.assertEqual(dec2.json()["status"], "rejected")
        done_job2 = await self._wait_job_terminal(job2_id)
        self.assertIn("denegada de forma segura", done_job2["response_text"])

    async def test_approval_timeout_defaults_to_safe_deny(self) -> None:
        conv_id = (
            await self.http.post(
                "/api/v1/conversations", headers=self.auth_headers, json={"project_id": "proj-b"}
            )
        ).json()["id"]

        r = await self.http.post(
            f"/api/v1/conversations/{conv_id}/instructions",
            headers=self.auth_headers,
            json={"text": "[ASK_PERMISSION] sin respuesta del usuario"},
        )
        job_id = r.json()["job"]["id"]
        done_job = await self._wait_job_terminal(job_id, timeout=12.0)
        self.assertEqual(done_job["status"], "completed")
        self.assertIn("denegada de forma segura", done_job["response_text"])

        all_apps = (await self.http.get("/api/v1/approvals?pending_only=false", headers=self.auth_headers)).json()
        self.assertEqual(all_apps[0]["status"], "expired_denied")
        self.assertEqual(all_apps[0]["decision"], "reject")

    async def test_cancel_job_and_workspace_conflict_protection(self) -> None:
        conv_a = (
            await self.http.post(
                "/api/v1/conversations", headers=self.auth_headers, json={"project_id": "proj-a"}
            )
        ).json()["id"]
        conv_a_sub = (
            await self.http.post(
                "/api/v1/conversations", headers=self.auth_headers, json={"project_id": "proj-a-sub"}
            )
        ).json()["id"]

        r_slow = await self.http.post(
            f"/api/v1/conversations/{conv_a}/instructions",
            headers=self.auth_headers,
            json={"text": "[SLOW] tarea larga en curso"},
        )
        self.assertEqual(r_slow.status_code, 202)
        job_id = r_slow.json()["job"]["id"]

        # Intento concurrente sobre subcarpeta solapada -> 409 Conflict
        r_conflict = await self.http.post(
            f"/api/v1/conversations/{conv_a_sub}/instructions",
            headers=self.auth_headers,
            json={"text": "Intento concurrente sobre subcarpeta"},
        )
        self.assertEqual(r_conflict.status_code, 409)

        # Cancelar trabajo en curso
        r_cancel = await self.http.post(f"/api/v1/jobs/{job_id}/cancel", headers=self.auth_headers)
        self.assertEqual(r_cancel.status_code, 200)
        done = await self._wait_job_terminal(job_id)
        self.assertEqual(done["status"], "cancelled")

    async def test_mobile_disconnect_does_not_cancel_job_and_replay_recovers_events(self) -> None:
        conv_id = (
            await self.http.post(
                "/api/v1/conversations", headers=self.auth_headers, json={"project_id": "proj-b"}
            )
        ).json()["id"]

        # 1. Conectar WS, lanzar trabajo lento, leer primer evento y desconectar abruptamente
        async with websockets.connect(f"{self.base_ws}/api/v1/ws", additional_headers=self.auth_headers) as ws:
            ready = json.loads(await asyncio.wait_for(ws.recv(), timeout=5.0))
            self.assertEqual(ready["type"], "ready")

            r = await self.http.post(
                f"/api/v1/conversations/{conv_id}/instructions",
                headers=self.auth_headers,
                json={"text": "[SLOW] sobrevivir desconexión móvil"},
            )
            job_id = r.json()["job"]["id"]
            first_ev = json.loads(await asyncio.wait_for(ws.recv(), timeout=5.0))
            last_seq = first_ev["event"]["seq"]
            # Al salir de async with se cierra el WebSocket simulando pérdida de señal móvil

        # 2. El trabajo continúa y finaliza correctamente pese a la desconexión del cliente
        done_job = await self._wait_job_terminal(job_id, timeout=10.0)
        self.assertEqual(done_job["status"], "completed")
        self.assertEqual(done_job["response_text"], "Parte 1. Parte 2. Parte 3.")

        # 3. Reconectar enviando since_seq para recuperar todos los eventos perdidos
        async with websockets.connect(f"{self.base_ws}/api/v1/ws") as ws2:
            await ws2.send(
                json.dumps(
                    {"type": "auth", "token": TEST_TOKEN, "since_seq": last_seq, "conversation_id": conv_id}
                )
            )
            ready2 = json.loads(await asyncio.wait_for(ws2.recv(), timeout=5.0))
            self.assertEqual(ready2["type"], "ready")

            replayed_types: list[str] = []
            while True:
                m = json.loads(await asyncio.wait_for(ws2.recv(), timeout=5.0))
                replayed_types.append(m["event"]["event_type"])
                if m["event"]["event_type"] == "job_completed":
                    break
            self.assertIn("text_delta", replayed_types)
            self.assertIn("job_completed", replayed_types)


if __name__ == "__main__":
    unittest.main()
