"""Genera y almacena de forma segura el token de Nexus IA Bridge fuera del repositorio.

Ubicación: %LOCALAPPDATA%\\NexusIA\\bridge.token (con permisos NTFS restringidos al usuario actual).
No guarda secretos dentro del repositorio ni en el código fuente.
"""

from __future__ import annotations

import os
import secrets
import subprocess
import sys
from pathlib import Path


def get_default_token_path() -> Path:
    local_app_data = os.environ.get("LOCALAPPDATA")
    if not local_app_data:
        raise RuntimeError("Variable de entorno LOCALAPPDATA no disponible.")
    return Path(local_app_data) / "NexusIA" / "bridge.token"


def restrict_ntfs_acl(path: Path) -> None:
    username = os.environ.get("USERNAME", "")
    if not username:
        return
    # Desactiva herencia y concede control solo al usuario actual
    subprocess.run(
        ["icacls", str(path), "/inheritance:r", "/grant:r", f"{username}:(R,W)"],
        check=True,
        capture_output=True,
        text=True,
    )


def main() -> int:
    force = "--force" in sys.argv
    quiet = "--quiet" in sys.argv
    token_path = get_default_token_path()
    token_path.parent.mkdir(parents=True, exist_ok=True)

    if token_path.exists() and not force:
        print(f"Ya existe un token seguro en: {token_path}")
        print("Usa --force si deseas rotarlo (los clientes deberán introducir el nuevo token).")
        return 0

    token = secrets.token_urlsafe(48)
    token_path.write_text(token + "\n", encoding="utf-8")
    restrict_ntfs_acl(token_path)

    print(f"Token generado y protegido con ACL NTFS exclusiva para tu usuario en:\n  {token_path}")
    if not quiet:
        print("\nCopia este token de forma segura en Nexus IA (no se guardará en logs ni en código):\n")
        print(token)
    else:
        print("Modo --quiet activo: el token no se muestra en consola ni en registros.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
