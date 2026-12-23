"""Pruebas unitarias de v1.7.0: validación y almacenamiento seguro de imágenes adjuntas en el chat."""

from __future__ import annotations

import base64
import tempfile
import unittest
from pathlib import Path

from nexus_bridge.attachments import (
    AttachmentValidationError,
    augment_instruction_with_attachments,
    detect_real_image_type,
    save_validated_image_attachments,
)
from nexus_bridge.models import ImageAttachmentIn

# PNG válido mínimo de 1x1 píxel
_TINY_PNG = (
    b"\x89PNG\r\n\x1a\n\x00\x00\x00\rIHDR\x00\x00\x00\x01\x00\x00\x00\x01"
    b"\x08\x02\x00\x00\x00\x90wS\xde\x00\x00\x00\x0cIDATx\x9cc`\x00\x00"
    b"\x00\x02\x00\x01H\xaf\xa4q\x00\x00\x00\x00IEND\xaeB`\x82"
)


class TestPhase13ChatAttachments(unittest.TestCase):
    def test_saves_valid_png_with_gitignore_and_builds_clean_prompt(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            b64 = base64.b64encode(_TINY_PNG).decode("ascii")
            att = ImageAttachmentIn(filename="captura error.png", mime_type="image/png", data_base64=b64)
            saved = save_validated_image_attachments(root, [att])
            self.assertEqual(len(saved), 1)
            self.assertTrue(saved[0].saved_path.exists())
            self.assertTrue((root / ".nexus" / ".gitignore").exists())
            self.assertEqual(saved[0].mime_type, "image/png")

            prompt, display = augment_instruction_with_attachments("Revisa este botón", saved)
            self.assertIn("read_file", prompt)
            self.assertIn(".nexus/attachments/", prompt)
            self.assertIn("📎 Imagen adjunta:", display)
            self.assertNotIn("base64", display)

    def test_rejects_forged_non_image_payload(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            fake = base64.b64encode(b"#!/bin/sh\nrm -rf /tmp/test\n").decode("ascii")
            att = ImageAttachmentIn(filename="fake.png", mime_type="image/png", data_base64=fake)
            with self.assertRaises(AttachmentValidationError):
                save_validated_image_attachments(root, [att])

    def test_detect_real_image_type_magic_bytes(self) -> None:
        self.assertEqual(detect_real_image_type(_TINY_PNG), ("image/png", ".png"))
        self.assertEqual(detect_real_image_type(b"\xff\xd8\xff\xe0" + b"\x00" * 16), ("image/jpeg", ".jpg"))
        self.assertEqual(detect_real_image_type(b"RIFF\x00\x00\x00\x00WEBP\x00\x00"), ("image/webp", ".webp"))
        self.assertIsNone(detect_real_image_type(b"plain text file"))


if __name__ == "__main__":
    unittest.main()
