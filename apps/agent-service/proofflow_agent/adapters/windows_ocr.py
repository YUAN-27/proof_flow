"""Offline Windows OCR for the PNG, JPEG and PDF types accepted by business-api."""

import os
import re
import subprocess
from pathlib import Path

from proofflow_agent.adapters.ocr import OcrResult, OcrUnavailableError


def clean_lines(raw: str) -> str:
    # Windows Chinese OCR often inserts word separators between individual Han characters.
    return "\n".join(
        re.sub(r"(?<=[\u3400-\u9fff])\s+(?=[\u3400-\u9fff])", "", line.strip())
        for line in raw.splitlines() if line.strip()
    )


class WindowsOcr:
    def __init__(self):
        if os.name != "nt":
            raise OcrUnavailableError("Windows OCR requires a Windows worker")
        self._shell = Path(os.environ["SystemRoot"]) / "System32/WindowsPowerShell/v1.0/powershell.exe"

    def extract(self, content: bytes, *, media_type: str) -> OcrResult:
        if media_type not in {"image/png", "image/jpeg", "application/pdf"}:
            raise ValueError("Unexpected attachment type")
        script = Path(__file__).with_name("recognize.ps1")
        try:
            process = subprocess.run(
                [str(self._shell), "-NoProfile", "-NonInteractive", "-File", str(script), media_type],
                input=content, capture_output=True, timeout=75, creationflags=subprocess.CREATE_NO_WINDOW,
            )
        except (OSError, subprocess.TimeoutExpired):
            raise OcrUnavailableError("Local recognition unavailable") from None
        if process.returncode == 2:
            return OcrResult(None)
        if process.returncode:
            raise OcrUnavailableError(f"Local OCR exited with status {process.returncode}")
        text = clean_lines(process.stdout.decode("utf-8"))
        return OcrResult(text if 0 < len(text.encode()) <= 512_000 else None)
