"""Utilidades de seguridad: autenticación en tiempo constante, validación de rutas y redacción."""

from __future__ import annotations

import hmac
import os
import re
from pathlib import Path
from typing import Any

SENSITIVE_KEY_NAMES = {
    "token",
    "api_token",
    "access_token",
    "refresh_token",
    "api_key",
    "apikey",
    "gemini_api_key",
    "authorization",
    "password",
    "passwd",
    "secret",
    "client_secret",
    "cookie",
    "set-cookie",
    "x-api-key",
    "x-antigravity-csrf-token",
    "credential",
    "credentials",
}

_SENSITIVE_VALUE_PATTERNS: list[tuple[re.Pattern[str], str]] = [
    (re.compile(r"(?i)\b(Bearer\s+)[A-Za-z0-9\-._~+/]+=*"), r"\1[REDACTED]"),
    (re.compile(r"\bAIza[0-9A-Za-z\-_]{20,}\b"), "[REDACTED_GOOGLE_KEY]"),
    (re.compile(r"\bya29\.[0-9A-Za-z\-_]+\b"), "[REDACTED_OAUTH_TOKEN]"),
    (re.compile(r"\bsk-[0-9A-Za-z\-_]{16,}\b"), "[REDACTED_API_KEY]"),
    (re.compile(r"\bgh[pousr]_[0-9A-Za-z]{20,}\b"), "[REDACTED_GH_TOKEN]"),
    (
        re.compile(r"(?i)(token|password|passwd|secret|api_key|apikey)\s*([=:])\s*['\"]?([^\s'\",;}{]+)['\"]?"),
        r"\1\2[REDACTED]",
    ),
]


def verify_token(provided: str | None, expected: str) -> bool:
    """Compara tokens en tiempo constante para evitar ataques de temporización."""
    if not provided or not expected:
        return False
    return hmac.compare_digest(provided.encode("utf-8"), expected.encode("utf-8"))


def extract_bearer_token(authorization_header: str | None) -> str | None:
    """Extrae el token de una cabecera HTTP 'Authorization: Bearer <token>'."""
    if not authorization_header:
        return None
    parts = authorization_header.strip().split(" ", 1)
    if len(parts) != 2 or parts[0].lower() != "bearer":
        return None
    token = parts[1].strip()
    return token if token else None


def redact_string(text: str) -> str:
    """Elimina posibles credenciales o tokens embebidos en cadenas de texto."""
    result = text
    for pattern, replacement in _SENSITIVE_VALUE_PATTERNS:
        result = pattern.sub(replacement, result)
    return result


METRIC_NON_SECRET_KEYS = {
    "inputtokens",
    "outputtokens",
    "thoughttokens",
    "totaltokens",
    "cachedreadtokens",
    "cachedwritetokens",
    "input_tokens",
    "output_tokens",
    "thinking_tokens",
    "total_tokens",
    "cache_read_tokens",
    "prompt_token_count",
    "candidates_token_count",
    "thoughts_token_count",
    "total_token_count",
    "cached_content_token_count",
}


def redact_sensitive(data: Any) -> Any:
    """Redacta recursivamente valores sensibles antes de guardarlos en logs o auditoría."""
    if data is None or isinstance(data, (bool, int, float)):
        return data
    if isinstance(data, str):
        return redact_string(data)
    if isinstance(data, dict):
        cleaned: dict[str, Any] = {}
        for k, v in data.items():
            key_str = str(k)
            key_lower = key_str.lower()
            if key_lower in METRIC_NON_SECRET_KEYS:
                cleaned[key_str] = v
            elif key_lower in SENSITIVE_KEY_NAMES or any(
                frag in key_lower for frag in ("secret", "password", "token", "api_key", "apikey")
            ):
                cleaned[key_str] = "[REDACTED]"
            else:
                cleaned[key_str] = redact_sensitive(v)
        return cleaned
    if isinstance(data, (list, tuple)):
        return [redact_sensitive(item) for item in data]
    return redact_string(str(data))


def canonicalize_directory(raw_path: str | Path) -> Path:
    """Resuelve una ruta a su forma canónica absoluta y valida que sea un directorio existente."""
    resolved = Path(raw_path).expanduser().resolve(strict=True)
    if not resolved.is_dir():
        raise ValueError(f"La ruta del proyecto no es un directorio válido: {resolved}")
    return resolved


def is_subpath(child: Path, parent: Path) -> bool:
    """Devuelve True si `child` es igual o está contenido dentro de `parent`."""
    c_str = os.path.normcase(str(child.resolve()))
    p_str = os.path.normcase(str(parent.resolve()))
    try:
        return os.path.commonpath([c_str, p_str]) == p_str
    except ValueError:
        # Unidades de disco distintas en Windows (p. ej. C:\ vs D:\)
        return False


def paths_overlap(path_a: Path, path_b: Path) -> bool:
    """Devuelve True si dos workspaces son idénticos o uno está anidado dentro del otro."""
    return is_subpath(path_a, path_b) or is_subpath(path_b, path_a)


def truncate_compact(text: str, max_len: int = 96) -> str:
    """Genera un resumen compacto apto para notificaciones móviles y un futuro reloj BLE."""
    normalized = " ".join(text.split())
    if len(normalized) <= max_len:
        return normalized
    return normalized[: max_len - 1].rstrip() + "…"
