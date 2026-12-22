"""Pruebas completas de Fase 7 para Nexus IA Bridge: migraciones, proyectos, conversaciones, cola y ACP."""

from __future__ import annotations

import asyncio
import sqlite3
import tempfile
import time
import unittest
from pathlib import Path

import httpx

from nexus_bridge.app import create_app
from nexus_bridge.config import AuthorizedProject, BridgeConfig
from nexus_bridge.database import BridgeDatabase
from tests.fake_backend import FakeAgentBackend
from tests.live_server_helper import run_test_uvicorn

TEST_TOKEN = "nexus_ia_bridge_phase7_test_token_0123456789abcdef"


class TestPhase7CommandCenter(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self) -> None:
        self._tmp = tempfile.TemporaryDirectory(prefix="nexus_phase7_test_")
        self.root = Path(self._tmp.name).resolve()
        self.proj_a = self.root / "proyecto_a"
        self.proj_a_sub = self.proj_a / "sub"
        self.proj_b = self.root / "proyecto_b"
        self.proj_a.mkdir()
        self.proj_a_sub.mkdir()
        self.proj_b.mkdir()

        self.db_path = self.root / "bridge_p7.db"
        self.backend = FakeAgentBackend()
        self.config = BridgeConfig(
            api_token=TEST_TOKEN,
            host="127.0.0.1",
            port=8765,
            backend="acp",
            database_path=self.db_path,
            approval_timeout_seconds=5,
            max_concurrent_jobs=2,
            allowed_projects={
                "proj-a": AuthorizedProject(id="proj-a", name="Proyecto A", path=self.proj_a, description="Principal"),
                "proj-a-sub": AuthorizedProject(id="proj-a-sub", name="Sub A", path=self.proj_a_sub, description="Solapado"),
                "proj-b": AuthorizedProject(id="proj-b", name="Proyecto B", path=self.proj_b, description="Independiente"),
            },
        )
        self.app = create_app(self.config, backend=self.backend)
        self._server_cm = run_test_uvicorn(self.app)
        self.base_http, _ = await self._server_cm.__aenter__()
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
            await asyncio.sleep(0.04)
        self.fail(f"Timeout esperando fin de {job_id}")

    async def test_legacy_sqlite_migration_preserves_existing_data(self) -> None:
        legacy_db = self.root / "legacy_phase5.db"
        con = sqlite3.connect(str(legacy_db))
        con.executescript(
            """
            CREATE TABLE conversations (
                id TEXT PRIMARY KEY, provider TEXT NOT NULL, backend_session_id TEXT NOT NULL,
                project_id TEXT NOT NULL, project_path TEXT NOT NULL, title TEXT NOT NULL,
                model TEXT, mode TEXT NOT NULL, status TEXT NOT NULL DEFAULT 'active',
                created_at TEXT NOT NULL, updated_at TEXT NOT NULL
            );
            CREATE TABLE jobs (
                id TEXT PRIMARY KEY, conversation_id TEXT NOT NULL, project_id TEXT NOT NULL,
                client_request_id TEXT, instruction_text TEXT NOT NULL, input_source TEXT NOT NULL DEFAULT 'text',
                status TEXT NOT NULL, response_text TEXT NOT NULL DEFAULT '', error_message TEXT,
                stop_reason TEXT, usage_json TEXT, created_at TEXT NOT NULL, started_at TEXT, finished_at TEXT
            );
            INSERT INTO conversations VALUES
                ('c-old', 'google-antigravity', 's-old', 'proj-a', '/tmp/a', 'Antigua', NULL, 'default', 'active', '2026-12-01T00:00:00Z', '2026-12-01T00:00:00Z');
            INSERT INTO jobs VALUES
                ('j-old-run', 'c-old', 'proj-a', 'req-1', 'tarea previa', 'voice', 'running', '', NULL, NULL, NULL, '2026-12-01T00:00:00Z', '2026-12-01T00:00:01Z', NULL);
            INSERT INTO jobs VALUES
                ('j-old-q', 'c-old', 'proj-a', 'req-2', 'pendiente previa', 'text', 'queued', '', NULL, NULL, NULL, '2026-12-01T00:00:02Z', NULL, NULL);
            """
        )
        con.commit()
        con.close()

        db = BridgeDatabase(legacy_db)
        await db.initialize()
        orphaned = await db.mark_orphaned_records_on_startup()
        self.assertGreaterEqual(orphaned, 2)

        conv = await db.get_conversation("c-old")
        self.assertIsNotNone(conv)
        self.assertEqual(conv["title"], "Antigua")
        self.assertEqual(conv["source_origin"], "nexus_ia")
        self.assertFalse(conv["archived"])

        j_run = await db.get_job("j-old-run")
        self.assertEqual(j_run["status"], "interrupted")
        self.assertTrue(j_run["recovery_required"])

        j_q = await db.get_job("j-old-q")
        self.assertEqual(j_q["status"], "paused_after_restart")
        self.assertTrue(j_q["recovery_required"])
        await db.close()

    async def test_project_preferences_stats_and_unauthorized_rejection(self) -> None:
        r_patch = await self.http.patch(
            "/api/v1/projects/proj-a/preferences",
            headers=self.auth_headers,
            json={"alias": "Mi App Principal", "favorite": True, "mark_accessed": True},
        )
        self.assertEqual(r_patch.status_code, 200)
        p = r_patch.json()
        self.assertEqual(p["alias"], "Mi App Principal")
        self.assertTrue(p["favorite"])
        self.assertIsNotNone(p["last_accessed_at"])

        # Proyecto fuera de la lista autorizada -> 403
        r_bad = await self.http.patch(
            "/api/v1/projects/carpeta-externa/preferences",
            headers=self.auth_headers,
            json={"alias": "Intento"},
        )
        self.assertEqual(r_bad.status_code, 403)

        # Crear conversación y comprobar contador
        await self.http.post(
            "/api/v1/conversations",
            headers=self.auth_headers,
            json={"project_id": "proj-a", "title": "Sprint 1"},
        )
        projs = (await self.http.get("/api/v1/projects", headers=self.auth_headers)).json()
        proj_a = next(x for x in projs if x["id"] == "proj-a")
        self.assertEqual(proj_a["conversations_count"], 1)
        self.assertEqual(proj_a["alias"], "Mi App Principal")
        self.assertEqual(proj_a["activity_status"], "idle")

    async def test_conversations_lifecycle_search_discover_fork_and_delete(self) -> None:
        c = (
            await self.http.post(
                "/api/v1/conversations",
                headers=self.auth_headers,
                json={
                    "project_id": "proj-a",
                    "title": "Arquitectura Inicial",
                    "model": "gemini-4-neon",
                    "mode": "plan",
                    "reasoning_effort": "medium",
                },
            )
        ).json()
        cid = c["id"]
        self.assertEqual(c["mode"], "plan")
        self.assertEqual(c["reasoning_effort"], "medium")
        self.assertEqual(c["source_origin"], "nexus_ia")

        # Enviar mensaje para probar búsqueda en mensajes
        r_ins = await self.http.post(
            f"/api/v1/conversations/{cid}/instructions",
            headers=self.auth_headers,
            json={"text": "Revisa el token secreto de migración alfa"},
        )
        await self._wait_job_terminal(r_ins.json()["job"]["id"])

        # Renombrar y marcar favorita
        r_upd = await self.http.patch(
            f"/api/v1/conversations/{cid}",
            headers=self.auth_headers,
            json={"title": "Arquitectura Revisada", "favorite": True},
        )
        self.assertEqual(r_upd.status_code, 200)
        self.assertEqual(r_upd.json()["title"], "Arquitectura Revisada")
        self.assertTrue(r_upd.json()["favorite"])

        # Búsqueda en mensajes
        hits = (
            await self.http.get("/api/v1/messages/search?q=migración", headers=self.auth_headers)
        ).json()
        self.assertGreaterEqual(len(hits), 1)
        self.assertEqual(hits[0]["conversation_id"], cid)

        # Bifurcar conversación vía ACP fork
        r_fork = await self.http.post(
            f"/api/v1/conversations/{cid}/fork?title=Rama%20Alternativa",
            headers=self.auth_headers,
        )
        self.assertEqual(r_fork.status_code, 201)
        forked = r_fork.json()
        self.assertEqual(forked["parent_conversation_id"], cid)
        self.assertEqual(forked["title"], "Rama Alternativa")

        # Descubrimiento de sesiones CLI/ACP con aviso explícito sobre Antigravity Desktop
        r_disc = await self.http.post(
            "/api/v1/projects/proj-a/discover-acp-conversations",
            headers=self.auth_headers,
        )
        self.assertEqual(r_disc.status_code, 200)
        disc = r_disc.json()
        self.assertTrue(disc["supported"])
        self.assertIn("Desktop", disc["desktop_notice"])

        # Archivar y filtrar
        await self.http.patch(f"/api/v1/conversations/{cid}", headers=self.auth_headers, json={"archived": True})
        active_list = (
            await self.http.get("/api/v1/conversations?project_id=proj-a", headers=self.auth_headers)
        ).json()
        self.assertFalse(any(x["id"] == cid for x in active_list))
        all_list = (
            await self.http.get(
                "/api/v1/conversations?project_id=proj-a&include_archived=true", headers=self.auth_headers
            )
        ).json()
        self.assertTrue(any(x["id"] == cid for x in all_list))

        # Eliminación exige confirm=true
        r_del_no = await self.http.delete(f"/api/v1/conversations/{cid}", headers=self.auth_headers)
        self.assertEqual(r_del_no.status_code, 400)
        r_del_yes = await self.http.delete(f"/api/v1/conversations/{cid}?confirm=true", headers=self.auth_headers)
        self.assertEqual(r_del_yes.status_code, 200)
        self.assertTrue(r_del_yes.json()["deleted"])
        self.assertIn("Nexus IA Bridge", r_del_yes.json()["scope_notice"])

    async def test_queue_sequential_same_project_reorder_cancel_and_parallel_independent(self) -> None:
        conv_a = (
            await self.http.post("/api/v1/conversations", headers=self.auth_headers, json={"project_id": "proj-a"})
        ).json()["id"]
        conv_b = (
            await self.http.post("/api/v1/conversations", headers=self.auth_headers, json={"project_id": "proj-b"})
        ).json()["id"]

        # 1. Lanzar trabajo lento en proj-a y trabajo lento SIMULTÁNEO en proj-b (proyectos independientes)
        j_a1 = (
            await self.http.post(
                f"/api/v1/conversations/{conv_a}/instructions",
                headers=self.auth_headers,
                json={"text": "[SLOW] trabajo A1", "enqueue_if_busy": True},
            )
        ).json()
        self.assertFalse(j_a1["queued"])

        j_b1 = (
            await self.http.post(
                f"/api/v1/conversations/{conv_b}/instructions",
                headers=self.auth_headers,
                json={"text": "[SLOW] trabajo B1 paralelo", "enqueue_if_busy": True},
            )
        ).json()
        self.assertFalse(j_b1["queued"])  # Corre en paralelo porque proj-b es independiente y max_concurrent=2

        # 2. Encolar dos trabajos adicionales en proj-a -> quedan en cola ordenados
        j_a2 = (
            await self.http.post(
                f"/api/v1/conversations/{conv_a}/instructions",
                headers=self.auth_headers,
                json={"text": "segundo trabajo A2", "enqueue_if_busy": True},
            )
        ).json()
        j_a3 = (
            await self.http.post(
                f"/api/v1/conversations/{conv_a}/instructions",
                headers=self.auth_headers,
                json={"text": "tercer trabajo A3", "enqueue_if_busy": True},
            )
        ).json()
        self.assertTrue(j_a2["queued"])
        self.assertTrue(j_a3["queued"])

        # 3. Reordenar cola: poner A3 antes de A2
        q_reord = (
            await self.http.post(
                "/api/v1/queue/reorder",
                headers=self.auth_headers,
                json={"job_ids": [j_a3["job"]["id"], j_a2["job"]["id"]]},
            )
        ).json()
        self.assertEqual(q_reord["queued_jobs"][0]["id"], j_a3["job"]["id"])

        # 4. Cancelar A2 mientras sigue en cola antes de ejecutarse
        r_cancel_q = await self.http.post(f"/api/v1/jobs/{j_a2['job']['id']}/cancel", headers=self.auth_headers)
        self.assertEqual(r_cancel_q.status_code, 200)
        self.assertEqual(r_cancel_q.json()["status"], "cancelled")

        # 5. Esperar a que A1, B1 y A3 finalicen secuencialmente sin conflictos
        done_a1 = await self._wait_job_terminal(j_a1["job"]["id"])
        done_b1 = await self._wait_job_terminal(j_b1["job"]["id"])
        done_a3 = await self._wait_job_terminal(j_a3["job"]["id"])
        self.assertEqual(done_a1["status"], "completed")
        self.assertEqual(done_b1["status"], "completed")
        self.assertEqual(done_a3["status"], "completed")

    async def test_capabilities_expose_only_safe_modes_and_concurrency_bounds(self) -> None:
        caps = (await self.http.get("/api/v1/capabilities", headers=self.auth_headers)).json()
        mode_values = [m["value"] for m in caps["safe_modes"]]
        self.assertEqual(set(mode_values), {"default", "plan"})
        self.assertNotIn("auto", mode_values)
        self.assertNotIn("accept-edits", mode_values)
        self.assertFalse(caps["desktop_conversations_accessible"])
        self.assertGreaterEqual(len(caps["models"]), 1)

        # Rechazar modo inseguro al crear conversación (422)
        bad_mode = await self.http.post(
            "/api/v1/conversations",
            headers=self.auth_headers,
            json={"project_id": "proj-a", "mode": "auto"},
        )
        self.assertEqual(bad_mode.status_code, 422)

        # Ajustar concurrencia válida y rechazar fuera de rango
        ok_conc = await self.http.patch(
            "/api/v1/settings/concurrency",
            headers=self.auth_headers,
            json={"max_concurrent_jobs": 3},
        )
        self.assertEqual(ok_conc.status_code, 200)
        self.assertEqual(ok_conc.json()["max_concurrent_jobs"], 3)

        bad_conc = await self.http.patch(
            "/api/v1/settings/concurrency",
            headers=self.auth_headers,
            json={"max_concurrent_jobs": 10},
        )
        self.assertEqual(bad_conc.status_code, 422)


if __name__ == "__main__":
    unittest.main()
