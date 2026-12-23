"""Pruebas automáticas de la Fase 12: QR de un solo uso, BOM UTF-8 y túnel privado embebido Windows."""

from __future__ import annotations

import asyncio
import hashlib
import json
import tempfile
import unittest
from pathlib import Path

from nexus_bridge.database import BridgeDatabase
from nexus_bridge.desktop_gui import (
    build_qr_pil_image,
    clean_markdown_to_plain_text,
    create_qr_pairing_payload,
    delete_mobile_activity_job,
    delete_revoked_device,
    detect_private_tunnel_info,
    discover_projects_for_gui,
    fetch_active_mobile_job,
    fetch_recent_mobile_activity,
    fetch_registered_devices,
    format_iso_to_local,
    format_mobile_summary_for_clipboard,
    load_json_config,
    rename_registered_device,
    resolve_connection_visual_state,
    resolve_project_path_for_activity,
    resolve_windows_update_from_release,
    revoke_registered_device,
    save_json_config,
    sort_mobile_peers_first,
    toggle_project_excluded,
)


class TestPhase12DesktopAndQrPairing(unittest.TestCase):
    def test_qr_pairing_payload_creates_single_use_hashed_code_without_master_token(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            db_path = tmp_path / "test_qr.db"
            cfg_path = tmp_path / "config.tailscale.json"
            save_json_config(
                cfg_path,
                {
                    "host": "127.0.0.1",
                    "port": 8765,
                    "database_path": str(db_path),
                    "authorized_roots": [str(tmp_path)],
                    "allowed_client_ips": [],
                },
            )
            loaded = load_json_config(cfg_path)
            self.assertEqual(loaded["port"], 8765)

            payload = create_qr_pairing_payload(
                cfg_path=cfg_path,
                https_url="https://demo-pc.tailnet.ts.net/",
                device_name="Poco F6 QR",
                ttl_seconds=300,
            )
            self.assertEqual(payload["v"], 1)
            self.assertEqual(payload["url"], "https://demo-pc.tailnet.ts.net")
            self.assertEqual(payload["transport"], "standalone")
            self.assertTrue(len(payload["code"]) >= 32)
            self.assertNotIn("nxdev_", json.dumps(payload))

            async def _verify_redeem() -> None:
                db = BridgeDatabase(db_path)
                await db.initialize()
                code_hash = hashlib.sha256(payload["code"].encode("utf-8")).hexdigest()
                first = await db.redeem_provisioning_code(code_hash)
                self.assertIsNotNone(first)
                self.assertEqual(first["device_name"], "Poco F6 QR")
                second = await db.redeem_provisioning_code(code_hash)
                self.assertIsNone(second)
                await db.close()

            asyncio.run(_verify_redeem())

    def test_load_json_config_handles_utf8_bom_safely(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            cfg_path = Path(tmp) / "config.tailscale.json"
            cfg_path.write_text(json.dumps({"port": 8765, "allowed_client_ips": ["100.84.16.82"]}), encoding="utf-8-sig")
            loaded = load_json_config(cfg_path)
            self.assertEqual(loaded["allowed_client_ips"], ["100.84.16.82"])

    def test_detect_private_tunnel_prefers_connected_embedded_tsnet(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            st_path = Path(tmp) / "tsnet_win_status.json"
            st_path.write_text(
                json.dumps(
                    {
                        "state": "Running",
                        "connected": True,
                        "dns_name": "nexus-ia-pc.tail1234.ts.net",
                        "self_ip": "100.64.0.10",
                        "user_login": "usuario@example.com",
                        "peers": [{"hostname": "nexus-ia-mobile", "os": "android", "ip": "100.64.0.20", "online": True}],
                    }
                ),
                encoding="utf-8",
            )
            info = detect_private_tunnel_info(
                status_path=st_path,
                external_info={"installed": False, "dns_name": "", "peers": []},
            )
            self.assertEqual(info["mode"], "embedded")
            self.assertTrue(info["connected"])
            self.assertEqual(info["dns_name"], "nexus-ia-pc.tail1234.ts.net")
            self.assertEqual(len(info["peers"]), 1)

    def test_windows_update_uses_exe_asset_version_to_avoid_loops(self) -> None:
        release_android_only = {
            "tag_name": "v1.4.1",
            "html_url": "https://github.com/Prevenpyme/nexus-ia/releases/tag/v1.4.1",
            "assets": [
                {
                    "name": "NexusIA-Setup-v1.4.0-Windows.exe",
                    "browser_download_url": "https://github.com/Prevenpyme/nexus-ia/releases/download/v1.4.1/NexusIA-Setup-v1.4.0-Windows.exe",
                },
                {
                    "name": "nexus-ia-mobile-v1.4.1-release.apk",
                    "browser_download_url": "https://github.com/Prevenpyme/nexus-ia/releases/download/v1.4.1/nexus-ia-mobile-v1.4.1-release.apk",
                },
            ],
        }
        self.assertIsNone(resolve_windows_update_from_release(release_android_only, "1.4.0"))

        release_windows_newer = {
            "tag_name": "v1.4.1",
            "assets": [
                {
                    "name": "NexusIA-Setup-v1.4.1-Windows.exe",
                    "browser_download_url": "https://github.com/Prevenpyme/nexus-ia/releases/download/v1.4.1/NexusIA-Setup-v1.4.1-Windows.exe",
                }
            ],
        }
        res = resolve_windows_update_from_release(release_windows_newer, "1.4.0")
        self.assertIsNotNone(res)
        assert res is not None
        self.assertEqual(res[0], "1.4.1")
        self.assertTrue(res[1].endswith(".exe"))

    def test_fetch_recent_mobile_activity_and_clipboard_format(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            db_path = tmp_path / "test_activity.db"
            cfg_path = tmp_path / "config.tailscale.json"
            save_json_config(cfg_path, {"port": 8765, "database_path": str(db_path)})

            import sqlite3

            async def _init_only() -> None:
                db = BridgeDatabase(db_path)
                await db.initialize()
                await db.close()

            asyncio.run(_init_only())
            con = sqlite3.connect(db_path)
            try:
                con.execute(
                    "INSERT INTO conversations (id, provider, backend_session_id, project_id, project_path, title, model, mode, created_at, updated_at) "
                    "VALUES ('conv-1', 'acp', 'sess-1', 'nexus-ia', 'C:/test', 'Mejora chat móvil', '', 'default', '2026-12-22T17:00:00Z', '2026-12-22T17:05:00Z')"
                )
                con.execute(
                    "INSERT INTO messages (conversation_id, role, content, input_source, created_at) "
                    "VALUES ('conv-1', 'user', 'Añade progreso inline al chat', 'voice', '2026-12-22T17:00:01Z')"
                )
                con.execute(
                    "INSERT INTO messages (conversation_id, role, content, input_source, created_at) "
                    "VALUES ('conv-1', 'assistant', 'He implementado la burbuja inline y publicado v1.4.1.', 'text', '2026-12-22T17:05:00Z')"
                )
                con.execute(
                    "INSERT INTO jobs (id, conversation_id, project_id, status, instruction_text, input_source, created_at, finished_at) "
                    "VALUES ('job-1', 'conv-1', 'nexus-ia', 'completed', 'Añade progreso inline al chat', 'voice', '2026-12-22T17:00:01Z', '2026-12-22T17:05:00Z')"
                )
                con.commit()
            finally:
                con.close()
            items = fetch_recent_mobile_activity(cfg_path, limit=5)
            self.assertEqual(len(items), 1)
            self.assertEqual(items[0]["project_id"], "nexus-ia")
            self.assertIn("progreso inline", items[0]["prompt"])
            self.assertIn("v1.4.1", items[0]["summary"])

            clip = format_mobile_summary_for_clipboard(items[0])
            self.assertIn("Nexus IA Mobile", clip)
            self.assertIn("nexus-ia", clip)
            self.assertIn("v1.4.1", clip)

    def test_build_qr_pil_image_generates_square_high_ecc_qr_with_logo(self) -> None:
        img = build_qr_pil_image('{"v":1,"url":"https://nexus-ia-pc.tailnet.ts.net","code":"abc123456"}', size_px=220)
        self.assertEqual(img.size, (220, 220))
        self.assertEqual(img.mode, "RGB")

    def test_v160_devices_active_job_and_project_visibility_helpers(self) -> None:
        import sqlite3

        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            proj_root = tmp_path / "PROYECTOS"
            proj_a = proj_root / "MiApp"
            proj_a.mkdir(parents=True)
            db_path = tmp_path / "test_v160.db"
            cfg_path = tmp_path / "config.tailscale.json"
            save_json_config(
                cfg_path,
                {
                    "port": 8765,
                    "database_path": str(db_path),
                    "authorized_roots": [str(proj_root)],
                    "excluded_projects": [],
                },
            )

            async def _init_db() -> None:
                db = BridgeDatabase(db_path)
                await db.initialize()
                await db.close()

            asyncio.run(_init_db())
            con = sqlite3.connect(db_path)
            try:
                con.execute(
                    "INSERT INTO authorized_devices (id, name, token_hash, transport, created_at) "
                    "VALUES ('dev-1', 'Poco F6', 'hash123', 'tailscale', '2026-12-23T07:00:00Z')"
                )
                con.execute(
                    "INSERT INTO conversations (id, provider, backend_session_id, project_id, project_path, title, model, mode, created_at, updated_at) "
                    "VALUES ('c-run', 'acp', 's-1', 'miapp', ?, 'Test', '', 'default', '2026-12-23T07:00:00Z', '2026-12-23T07:00:00Z')",
                    (str(proj_a),),
                )
                con.execute(
                    "INSERT INTO jobs (id, conversation_id, project_id, status, instruction_text, input_source, created_at) "
                    "VALUES ('j-run', 'c-run', 'miapp', 'running', 'Revisar pruebas', 'voice', '2026-12-23T07:01:00Z')"
                )
                con.commit()
            finally:
                con.close()

            devs = fetch_registered_devices(cfg_path)
            self.assertEqual(len(devs), 1)
            self.assertTrue(devs[0]["active"])
            self.assertTrue(revoke_registered_device(cfg_path, "dev-1"))
            devs_after = fetch_registered_devices(cfg_path)
            self.assertFalse(devs_after[0]["active"])

            active_job = fetch_active_mobile_job(cfg_path)
            self.assertIsNotNone(active_job)
            assert active_job is not None
            self.assertEqual(active_job["project_id"], "miapp")

            projs = discover_projects_for_gui(cfg_path)
            self.assertEqual(len(projs), 1)
            self.assertFalse(projs[0]["excluded"])
            toggle_project_excluded(cfg_path, "MiApp", exclude=True)
            self.assertTrue(discover_projects_for_gui(cfg_path)[0]["excluded"])
            self.assertEqual(resolve_project_path_for_activity(cfg_path, "miapp"), proj_a.resolve())

            # v1.6.1: renombrar dispositivo, borrar revocado, borrar actividad, limpiar Markdown y ordenar móviles
            self.assertTrue(rename_registered_device(cfg_path, "dev-1", "Poco F6 Emilio"))
            self.assertEqual(fetch_registered_devices(cfg_path)[0]["name"], "Poco F6 Emilio")
            self.assertTrue(delete_revoked_device(cfg_path, "dev-1"))
            self.assertEqual(fetch_registered_devices(cfg_path), [])
            self.assertTrue(delete_mobile_activity_job(cfg_path, "j-run"))
            self.assertIsNone(fetch_active_mobile_job(cfg_path))

            cleaned = clean_markdown_to_plain_text("### Título\n- **Listo** en [app.py](file:///C:/app.py) con `ok`")
            self.assertNotIn("**", cleaned)
            self.assertNotIn("###", cleaned)
            self.assertNotIn("file:///", cleaned)
            self.assertIn("• Listo en app.py con ok", cleaned)
            self.assertEqual(len(format_iso_to_local("2026-12-23T07:00:00Z")), 16)

            peers = [
                {"hostname": "PC-WIN", "os": "windows", "ip": "100.1.1.1", "online": True},
                {"hostname": "PocoF6", "os": "android", "ip": "100.1.1.2", "online": True},
            ]
            self.assertEqual(sort_mobile_peers_first(peers)[0]["hostname"], "PocoF6")

            # v1.6.2: estados reales del visor gráfico Móvil <-> PC
            ts_online = {"connected": True, "dns_name": "nexus-ia-pc.ts.net", "peers": peers}
            st_conn, _, lbl = resolve_connection_visual_state(ts_online, True, None, [{"name": "Poco F6 Emilio", "active": True}])
            self.assertEqual(st_conn, "connected")
            self.assertEqual(lbl, "Poco F6 Emilio")

            st_work, txt_work, _ = resolve_connection_visual_state(ts_online, True, {"project_id": "nexus-ia"}, [])
            self.assertEqual(st_work, "working")
            self.assertIn("nexus-ia", txt_work)

            ts_no_mobile = {"connected": True, "dns_name": "nexus-ia-pc.ts.net", "peers": []}
            self.assertEqual(resolve_connection_visual_state(ts_no_mobile, True, None, [])[0], "standby")
            self.assertEqual(resolve_connection_visual_state(ts_online, False, None, [])[0], "disconnected")


if __name__ == "__main__":
    unittest.main()
