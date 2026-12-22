"""Punto de entrada ejecutable para Nexus IA Bridge."""

from __future__ import annotations

import logging
import sys
from pathlib import Path

import uvicorn

from .app import create_app
from .config import load_config
from .security import redact_string


class _RedactingFilter(logging.Filter):
    """Evita que credenciales o tokens aparezcan en los logs del servidor."""

    def filter(self, record: logging.LogRecord) -> bool:
        try:
            rendered = record.getMessage()
            record.msg = redact_string(rendered)
            record.args = ()
        except Exception:
            if isinstance(record.msg, str):
                record.msg = redact_string(record.msg)
        return True


def configure_logging() -> None:
    import os

    log_file = os.environ.get("NEXUS_IA_LOG_FILE", "").strip()
    if not log_file and (sys.stdout is None or sys.stderr is None):
        local_app = os.environ.get("LOCALAPPDATA") or str(Path.home())
        log_file = str(Path(local_app) / "NexusIA" / "logs" / "bridge.log")
    handlers: list[logging.Handler] = []
    if log_file:
        log_path = Path(log_file)
        log_path.parent.mkdir(parents=True, exist_ok=True)
        handlers.append(logging.FileHandler(log_path, encoding="utf-8"))
    else:
        handlers.append(logging.StreamHandler())

    logging.basicConfig(
        level=logging.INFO,
        format="%(asctime)s [%(levelname)s] %(name)s: %(message)s",
        handlers=handlers,
        force=True,
    )
    filt = _RedactingFilter()
    for handler in logging.getLogger().handlers:
        handler.addFilter(filt)


def _wait_for_bind_address(host: str, port: int, max_wait_seconds: int = 60) -> None:
    """Espera a que la IP privada (p. ej. interfaz Tailscale tras reinicio) esté disponible antes de enlazar."""
    import socket
    import time

    if host in ("127.0.0.1", "localhost", "::1"):
        return

    log = logging.getLogger(__name__)
    deadline = time.monotonic() + max_wait_seconds
    attempt = 0
    while True:
        attempt += 1
        sock = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        try:
            sock.bind((host, port))
            sock.close()
            if attempt > 1:
                log.info("Interfaz %s disponible tras %d intentos.", host, attempt)
            return
        except OSError as exc:
            sock.close()
            if time.monotonic() >= deadline:
                log.error("La dirección %s:%d no estuvo disponible tras %ds: %s", host, port, max_wait_seconds, exc)
                raise
            # WinError 10049 = dirección aún no asignada a ninguna interfaz (Tailscale iniciándose)
            if attempt == 1:
                log.info("Esperando a que la interfaz %s esté lista tras inicio de Windows…", host)
            time.sleep(2.0)


def main() -> int:
    import os

    configure_logging()
    config_arg = Path(sys.argv[1]) if len(sys.argv) > 1 else None
    config = load_config(config_arg)
    _wait_for_bind_address(config.host, config.port)
    app = create_app(config)
    logging.getLogger(__name__).info(
        "Iniciando Nexus IA Bridge en http://%s:%d (backend=%s, proyectos=%d)",
        config.host,
        config.port,
        config.backend,
        len(config.allowed_projects),
    )
    # Bajo pythonw.exe o PyInstaller --windowed sys.stdout/stderr pueden ser None; evitar log_config por defecto de uvicorn.
    # proxy_headers=False garantiza que Uvicorn nunca reescriba client.host con X-Forwarded-For.
    log_config = (
        None
        if (sys.stdout is None or sys.stderr is None or os.environ.get("NEXUS_IA_LOG_FILE", "").strip())
        else uvicorn.config.LOGGING_CONFIG
    )
    uvicorn.run(
        app,
        host=config.host,
        port=config.port,
        log_level="info",
        log_config=log_config,
        proxy_headers=False,
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
