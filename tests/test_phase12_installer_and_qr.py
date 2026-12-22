"""Pruebas automáticas de la Fase 12A: generador QR de un solo uso y configuración GUI Windows."""

from __future__ import annotations

import asyncio
import hashlib
import json
import tempfile
import unittest
from pathlib import Path

from nexus_bridge.database import BridgeDatabase
from nexus_bridge.desktop_gui import create_qr_pairing_payload, load_json_config, save_json_config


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

            # Verificar que el código existe en SQLite solo como hash SHA-256 y se consume una única vez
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


if __name__ == "__main__":
    unittest.main()
