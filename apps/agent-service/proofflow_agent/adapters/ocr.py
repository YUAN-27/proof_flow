from dataclasses import dataclass
from typing import Protocol


@dataclass(frozen=True, slots=True)
class OcrResult:
    """Recognized text, or None when the evidence is unreadable."""

    text: str | None

    def __post_init__(self) -> None:
        if self.text is not None and not self.text.strip():
            raise ValueError("Use None for unreadable evidence")


class OcrUnavailableError(Exception):
    """A temporary adapter failure. The job can be reclaimed later."""


class OcrAdapter(Protocol):
    def extract(self, content: bytes, *, media_type: str) -> OcrResult:
        """Extract text or raise OcrUnavailableError for a temporary failure."""
        ...
