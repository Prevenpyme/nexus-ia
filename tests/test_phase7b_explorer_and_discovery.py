"""Pruebas funcionales y de seguridad de la Fase 7B: auto-descubrimiento, explorador solo lectura y Git."""

from __future__ import annotations

import os
import subprocess
import tempfile
import unittest
from pathlib import Path

import httpx

from nexus_bridge.app import create_app
from nexus_bridge.config import AuthorizedProject, BridgeConfig
from tests.fake_backend import FakeAgentBackend
from tests.live_server_helper import run_test_uvicorn

TEST_TOKEN = "nexus_ia_bridge_phase7b_test_token_0123456789abcdef"


class TestPhase7bExplorerAndDiscovery(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self) -> None:
        self._tmp = tempfile.TemporaryDirectory(prefix="nexus_phase7b_test_")
        self.root = Path(self._tmp.name).resolve()
        self.dev_root = self.root / "PROYECTOS"
        self.outside_dir = self.root / "FUERA_AUTORIZADO"
        self.dev_root.mkdir()
        self.outside_dir.mkdir()
        (self.outside_dir / "secreto_externo.txt").write_text("NO_DEBE_LEERSE", encoding="utf-8")

        # 1. Proyecto SIN Git
        self.proj_nogit = self.dev_root / "Mi App Sin Git"
        (self.proj_nogit / "src").mkdir(parents=True)
        (self.proj_nogit / "README.md").write_text("# Mi App\n\nDocumento Markdown de prueba.\n", encoding="utf-8")
        (self.proj_nogit / "src" / "main.py").write_text(
            'def hello():\n    return "hola"\n'
            'api_key = "AIzaSyD-1234567890abcdef1234567890abcde"\n',
            encoding="utf-8",
        )
        # Archivo PNG mínimo válido (cabecera PNG)
        (self.proj_nogit / "logo.png").write_bytes(b"\x89PNG\r\n\x1a\n\x00\x00\x00\rIHDR")
        # Archivo PDF mínimo válido
        (self.proj_nogit / "informe.pdf").write_bytes(b"%PDF-1.4\n1 0 obj<<>>endobj\n%%EOF")
        # Archivo sensible por nombre (.env) y por contenido (clave privada con extensión inocua .txt)
        (self.proj_nogit / ".env").write_text("DB_PASSWORD=supersecretpassword123\n", encoding="utf-8")
        (self.proj_nogit / "notas_disfrazadas.txt").write_text(
            "-----BEGIN RSA PRIVATE KEY-----\nMIIEpAIBAAKCAQEAtest\n-----END RSA PRIVATE KEY-----\n",
            encoding="utf-8",
        )
        (self.proj_nogit / "volcado_vars.txt").write_text(
            "API_KEY=valor_muy_secreto_123456\nCLIENT_SECRET=otro_secreto_987654\n",
            encoding="utf-8",
        )

        # 2. Proyecto excluido
        self.proj_excluded = self.dev_root / "Carpeta Excluida"
        self.proj_excluded.mkdir()
        (self.proj_excluded / "a.txt").write_text("excluido", encoding="utf-8")

        # 3. Proyecto CON Git real
        self.proj_git = self.dev_root / "RepoGit"
        self.proj_git.mkdir()
        (self.proj_git / "app.py").write_text("print('v1')\n", encoding="utf-8")
        self._git(self.proj_git, "init")
        self._git(self.proj_git, "config", "user.email", "test@nexusia.local")
        self._git(self.proj_git, "config", "user.name", "Nexus Tester")
        self._git(self.proj_git, "add", "app.py")
        self._git(self.proj_git, "commit", "-m", "Commit inicial")
        # Cambio sin confirmar con un secreto para verificar redacción en Git diff
        (self.proj_git / "app.py").write_text(
            "print('v2')\nTOKEN = 'ghp_1234567890abcdef1234567890abcdef1234'\n",
            encoding="utf-8",
        )

        # 4. Intentar crear un NTFS junction en Windows apuntando fuera de la raíz autorizada
        self.junction_created = False
        junction_path = self.proj_nogit / "escape_junction"
        if os.name == "nt":
            rc = subprocess.run(
                ["cmd", "/c", "mklink", "/J", str(junction_path), str(self.outside_dir)],
                capture_output=True,
                text=True,
            ).returncode
            self.junction_created = rc == 0

        self.db_path = self.root / "bridge_p7b.db"
        self.backend = FakeAgentBackend()
        self.config = BridgeConfig(
            api_token=TEST_TOKEN,
            host="127.0.0.1",
            port=8765,
            backend="acp",
            database_path=self.db_path,
            approval_timeout_seconds=5,
            authorized_roots=(self.dev_root,),
            excluded_projects=("Carpeta Excluida",),
            allowed_projects={
                # Misma ruta que Mi App Sin Git -> debe deduplicarse sin aparecer 2 veces
                "mi-app-explicit": AuthorizedProject(
                    id="mi-app-explicit",
                    name="Mi App Sin Git",
                    path=self.proj_nogit,
                ),
            },
        )
        self.app = create_app(self.config, backend=self.backend)
        self._server_cm = run_test_uvicorn(self.app)
        self.base_http, _ = await self._server_cm.__aenter__()
        self.auth_headers = {"Authorization": f"Bearer {TEST_TOKEN}"}
        self.http = httpx.AsyncClient(base_url=self.base_http, timeout=15.0)

    @staticmethod
    def _git(cwd: Path, *args: str) -> None:
        subprocess.run(["git", *args], cwd=str(cwd), check=True, capture_output=True)

    async def asyncTearDown(self) -> None:
        await self.http.aclose()
        await self._server_cm.__aexit__(None, None, None)
        # Eliminar junction antes de limpiar tempdir en Windows
        jp = self.proj_nogit / "escape_junction"
        if self.junction_created and jp.exists():
            subprocess.run(["cmd", "/c", "rmdir", str(jp)], capture_output=True)
        self._tmp.cleanup()

    async def test_auto_discovery_git_and_non_git_dedup_exclusions_and_live_refresh(self) -> None:
        projs = (await self.http.get("/api/v1/projects?refresh=true", headers=self.auth_headers)).json()
        ids = {p["id"] for p in projs}
        names = [p["name"] for p in projs]

        # Deduplicación: Mi App Sin Git solo aparece 1 vez
        self.assertEqual(names.count("Mi App Sin Git"), 1)
        self.assertIn("mi-app-explicit", ids)
        self.assertIn("repogit", ids)
        # Excluido no aparece
        self.assertNotIn("Carpeta Excluida", names)

        repo_p = next(p for p in projs if p["id"] == "repogit")
        self.assertTrue(repo_p["has_git"])
        self.assertGreaterEqual(repo_p["git_changed_count"], 1)

        nogit_p = next(p for p in projs if p["id"] == "mi-app-explicit")
        self.assertFalse(nogit_p["has_git"])
        self.assertIsNotNone(nogit_p["last_modified_at"])

        # Crear un nuevo proyecto en Windows -> debe aparecer automáticamente al refrescar
        nuevo = self.dev_root / "Nuevo Proyecto Live"
        nuevo.mkdir()
        (nuevo / "index.html").write_text("<h1>Hola</h1>", encoding="utf-8")

        projs2 = (await self.http.get("/api/v1/projects?refresh=true", headers=self.auth_headers)).json()
        self.assertTrue(any(p["name"] == "Nuevo Proyecto Live" for p in projs2))

    async def test_explorer_readonly_tree_code_markdown_image_pdf_download_and_recent(self) -> None:
        tree = (
            await self.http.get("/api/v1/projects/mi-app-explicit/tree", headers=self.auth_headers)
        ).json()
        entry_names = {e["name"] for e in tree["entries"]}
        self.assertIn("README.md", entry_names)
        self.assertIn("src", entry_names)
        self.assertIn("logo.png", entry_names)
        self.assertIn("informe.pdf", entry_names)
        # Archivos sensibles y junctions ocultos en el listado
        self.assertNotIn(".env", entry_names)
        self.assertNotIn("escape_junction", entry_names)
        self.assertGreaterEqual(tree["hidden_sensitive_count"], 1)

        # Markdown
        md = (
            await self.http.get("/api/v1/projects/mi-app-explicit/file?path=README.md", headers=self.auth_headers)
        ).json()
        self.assertEqual(md["content_kind"], "markdown")
        self.assertIn("# Mi App", md["content"])

        # Código con secreto embebido -> redactado automáticamente
        py = (
            await self.http.get("/api/v1/projects/mi-app-explicit/file?path=src/main.py", headers=self.auth_headers)
        ).json()
        self.assertEqual(py["content_kind"], "text")
        self.assertEqual(py["language"], "python")
        self.assertIn("[REDACTED_SECRET]", py["content"])
        self.assertNotIn("AIzaSyD-", py["content"])
        self.assertGreaterEqual(py["redacted_secrets_count"], 1)

        # Imagen y PDF + descarga
        img = (
            await self.http.get("/api/v1/projects/mi-app-explicit/file?path=logo.png", headers=self.auth_headers)
        ).json()
        self.assertEqual(img["content_kind"], "image")

        pdf = (
            await self.http.get("/api/v1/projects/mi-app-explicit/file?path=informe.pdf", headers=self.auth_headers)
        ).json()
        self.assertEqual(pdf["content_kind"], "pdf")

        dl = await self.http.get("/api/v1/projects/mi-app-explicit/download?path=informe.pdf", headers=self.auth_headers)
        self.assertEqual(dl.status_code, 200)
        self.assertTrue(dl.content.startswith(b"%PDF-1.4"))

        # Archivos recientes
        rec = (
            await self.http.get("/api/v1/projects/mi-app-explicit/recent-files", headers=self.auth_headers)
        ).json()
        self.assertTrue(any(r["path"] == "src/main.py" for r in rec))
        self.assertFalse(any(r["name"] == ".env" for r in rec))

    async def test_explorer_security_blocks_traversal_junctions_secrets_and_has_no_write(self) -> None:
        # 1. Path traversal .. -> 403
        r_trav = await self.http.get(
            "/api/v1/projects/mi-app-explicit/file?path=../../FUERA_AUTORIZADO/secreto_externo.txt",
            headers=self.auth_headers,
        )
        self.assertEqual(r_trav.status_code, 403)

        # 2. NTFS Junction escape en Windows -> 403
        if self.junction_created:
            r_junc = await self.http.get(
                "/api/v1/projects/mi-app-explicit/file?path=escape_junction/secreto_externo.txt",
                headers=self.auth_headers,
            )
            self.assertEqual(r_junc.status_code, 403)

        # 3. Archivo .env -> 403 en vista previa y en descarga
        self.assertEqual(
            (await self.http.get("/api/v1/projects/mi-app-explicit/file?path=.env", headers=self.auth_headers)).status_code,
            403,
        )
        self.assertEqual(
            (await self.http.get("/api/v1/projects/mi-app-explicit/download?path=.env", headers=self.auth_headers)).status_code,
            403,
        )

        # 4. Clave privada disfrazada en archivo .txt -> 403 en vista previa y en descarga (defensa por contenido)
        self.assertEqual(
            (await self.http.get("/api/v1/projects/mi-app-explicit/file?path=notas_disfrazadas.txt", headers=self.auth_headers)).status_code,
            403,
        )
        self.assertEqual(
            (await self.http.get("/api/v1/projects/mi-app-explicit/download?path=notas_disfrazadas.txt", headers=self.auth_headers)).status_code,
            403,
        )

        # 5. Volcado de variables secretas en .txt -> 403
        self.assertEqual(
            (await self.http.get("/api/v1/projects/mi-app-explicit/file?path=volcado_vars.txt", headers=self.auth_headers)).status_code,
            403,
        )

        # 6. Solo lectura: no existen endpoints PUT/POST/DELETE sobre /file
        r_put = await self.http.put(
            "/api/v1/projects/mi-app-explicit/file?path=README.md",
            headers=self.auth_headers,
            json={"content": "intento"},
        )
        self.assertIn(r_put.status_code, (404, 405))

        # 7. Auditoría registra bloqueos sin filtrar contenidos ni tokens
        aud = (await self.http.get("/api/v1/audit", headers=self.auth_headers)).text
        self.assertNotIn("supersecretpassword123", aud)
        self.assertNotIn("MIIEpAIBAAKCAQEAtest", aud)
        self.assertNotIn(TEST_TOKEN, aud)

    async def test_git_status_branches_commits_and_redacted_diff(self) -> None:
        # Proyecto sin Git -> degradación limpia
        nogit = (await self.http.get("/api/v1/projects/mi-app-explicit/git", headers=self.auth_headers)).json()
        self.assertFalse(nogit["is_git_repo"])

        # Proyecto con Git -> rama, commit y archivos modificados
        g = (await self.http.get("/api/v1/projects/repogit/git", headers=self.auth_headers)).json()
        self.assertTrue(g["is_git_repo"])
        self.assertTrue(len(g["branches"]) >= 1)
        self.assertEqual(g["recent_commits"][0]["subject"], "Commit inicial")
        self.assertTrue(any(f["path"] == "app.py" for f in g["changed_files"]))

        # Diff redacta el token GitHub introducido en el cambio
        diff = (
            await self.http.get("/api/v1/projects/repogit/git/diff?path=app.py", headers=self.auth_headers)
        ).json()
        self.assertIn("+print('v2')", diff["diff"])
        self.assertIn("[REDACTED_SECRET]", diff["diff"])
        self.assertNotIn("ghp_1234567890", diff["diff"])
        self.assertGreaterEqual(diff["redacted_secrets_count"], 1)


if __name__ == "__main__":
    unittest.main()
