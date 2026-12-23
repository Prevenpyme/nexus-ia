"""Gestión segura de imágenes adjuntas enviadas desde el chat de Nexus IA Mobile (v1.7.0).

Garantías de seguridad:
- Solo acepta PNG, JPEG y WEBP validados por sus bytes mágicos reales (nunca solo por extensión/MIME).
- Límite estricto de tamaño (máximo 6 MB por imagen, máximo 3 imágenes por mensaje).
- Guarda los adjuntos exclusivamente dentro de `<proyecto>/.nexus/attachments/` y crea
  `<proyecto>/.nexus/.gitignore` (`*`) para evitar que las capturas entren accidentalmente en Git.
- Nunca escribe base64 en SQLite ni en los logs del servidor.
"""

from __future__ import annotations

import base64
import binascii
import re
import uuid
from dataclasses import dataclass
from datetime import datetime, timezone
from pathlib import Path
from typing import Sequence

from .models import ImageAttachmentIn

MAX_IMAGE_BYTES = 6 * 1024 * 1024  # 6 MB por imagen
MAX_ATTACHMENTS_PER_MESSAGE = 3
_SAFE_NAME_RE = re.compile(r"[^A-Za-z0-9._-]+")


class AttachmentValidationError(ValueError):
    """Error de validación de imagen adjunta (formato inválido, corrupta o tamaño excedido)."""


@dataclass(frozen=True)
class SavedImageAttachment:
    original_name: str
    mime_type: str
    saved_path: Path
    rel_path: str
    size_bytes: int


def detect_real_image_type(data: bytes) -> tuple[str, str] | None:
    """Valida los bytes mágicos reales de la imagen y devuelve (mime_type, extension) o None."""
    if len(data) < 12:
        return None
    if data.startswith(b"\x89PNG\r\n\x1a\n"):
        return ("image/png", ".png")
    if data.startswith(b"\xff\xd8\xff"):
        return ("image/jpeg", ".jpg")
    if data[:4] == b"RIFF" and data[8:12] == b"WEBP":
        return ("image/webp", ".webp")
    return None


def _sanitize_filename(name: str) -> str:
    base = Path(name).name.strip()
    clean = _SAFE_NAME_RE.sub("_", base).strip("._")
    return (clean[:64] or "captura")


def save_validated_image_attachments(
    project_root: Path,
    attachments: Sequence[ImageAttachmentIn],
) -> list[SavedImageAttachment]:
    """Valida y guarda imágenes adjuntas en `<project_root>/.nexus/attachments/`."""
    if len(attachments) > MAX_ATTACHMENTS_PER_MESSAGE:
        raise AttachmentValidationError(
            f"Máximo {MAX_ATTACHMENTS_PER_MESSAGE} imágenes por mensaje."
        )
    if not attachments:
        return []

    nexus_dir = project_root / ".nexus"
    attach_dir = nexus_dir / "attachments"
    attach_dir.mkdir(parents=True, exist_ok=True)

    # Garantizar que .nexus/.gitignore excluye los adjuntos temporales de Git
    gitignore_path = nexus_dir / ".gitignore"
    if not gitignore_path.exists():
        gitignore_path.write_text("# Archivos locales temporales de Nexus IA\n*\n", encoding="utf-8")

    stamp = datetime.now(timezone.utc).strftime("%Y%m%d_%H%M%S")
    saved: list[SavedImageAttachment] = []

    for att in attachments:
        try:
            raw = base64.b64decode(att.data_base64, validate=True)
        except (binascii.Error, ValueError) as exc:
            raise AttachmentValidationError(f"Imagen «{att.filename}» con codificación base64 inválida.") from exc

        if not raw:
            raise AttachmentValidationError(f"Imagen «{att.filename}» vacía.")
        if len(raw) > MAX_IMAGE_BYTES:
            raise AttachmentValidationError(
                f"Imagen «{att.filename}» supera el límite máximo de {MAX_IMAGE_BYTES // (1024 * 1024)} MB."
            )

        detected = detect_real_image_type(raw)
        if detected is None:
            raise AttachmentValidationError(
                f"Archivo «{att.filename}» no es una imagen PNG, JPEG o WEBP válida."
            )
        real_mime, ext = detected
        safe_stem = Path(_sanitize_filename(att.filename)).stem or "captura"
        short_id = uuid.uuid4().hex[:8]
        out_name = f"{stamp}_{short_id}_{safe_stem}{ext}"
        out_path = (attach_dir / out_name).resolve()

        # Confirmar confinamiento estricto dentro de attach_dir
        if attach_dir.resolve() not in out_path.parents:
            raise AttachmentValidationError("Ruta de adjunto fuera del directorio autorizado.")

        out_path.write_bytes(raw)
        saved.append(
            SavedImageAttachment(
                original_name=_sanitize_filename(att.filename),
                mime_type=real_mime,
                saved_path=out_path,
                rel_path=f".nexus/attachments/{out_name}",
                size_bytes=len(raw),
            )
        )

    return saved


def augment_instruction_with_attachments(
    user_text: str,
    saved: Sequence[SavedImageAttachment],
) -> tuple[str, str]:
    """Devuelve (prompt_para_agente, texto_limpio_para_chat)."""
    clean_user = user_text.strip()
    if not saved:
        return clean_user, clean_user

    names = ", ".join(item.original_name for item in saved)
    display_text = f"{clean_user}\n📎 Imagen adjunta: {names}" if clean_user else f"📎 Imagen adjunta: {names}"

    lines = [
        clean_user or "Analiza la imagen adjunta enviada desde el móvil.",
        "",
        "---",
        "El usuario ha adjuntado las siguientes imágenes desde Nexus IA Mobile. "
        "Usa tu herramienta `read_file` sobre estas rutas exactas para inspeccionarlas antes de responder:",
    ]
    for item in saved:
        posix_path = str(item.saved_path).replace("\\", "/")
        lines.append(f"- {item.original_name} ({item.mime_type}): {posix_path}")

    return "\n".join(lines), display_text
