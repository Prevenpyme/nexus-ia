"""Utilidad para levantar Nexus IA Bridge real en 127.0.0.1:<puerto_libre> durante las pruebas."""

from __future__ import annotations

import asyncio
import socket
from contextlib import asynccontextmanager
from typing import AsyncIterator

import uvicorn
from fastapi import FastAPI


def find_free_loopback_port() -> int:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as s:
        s.bind(("127.0.0.1", 0))
        return int(s.getsockname()[1])


@asynccontextmanager
async def run_test_uvicorn(app: FastAPI) -> AsyncIterator[tuple[str, str]]:
    """Arranca uvicorn en 127.0.0.1 en segundo plano y devuelve (base_http_url, base_ws_url)."""
    port = find_free_loopback_port()
    uv_config = uvicorn.Config(
        app=app,
        host="127.0.0.1",
        port=port,
        log_level="warning",
        access_log=False,
        proxy_headers=False,
    )
    server = uvicorn.Server(uv_config)
    server.install_signal_handlers = lambda: None  # type: ignore[method-assign]
    task = asyncio.create_task(server.serve())
    try:
        for _ in range(100):
            if server.started:
                break
            if task.done():
                exc = task.exception()
                raise RuntimeError(f"Uvicorn terminó antes de arrancar: {exc}")
            await asyncio.sleep(0.05)
        if not server.started:
            raise TimeoutError("Timeout esperando arranque de Uvicorn de pruebas")
        yield f"http://127.0.0.1:{port}", f"ws://127.0.0.1:{port}"
    finally:
        server.should_exit = True
        try:
            await asyncio.wait_for(task, timeout=10.0)
        except asyncio.TimeoutError:
            task.cancel()
            try:
                await task
            except asyncio.CancelledError:
                pass
