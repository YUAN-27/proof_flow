"""In-memory and atomic JSON implementations of the checkpoint store."""

import os
from abc import ABC, abstractmethod
from hashlib import sha256
from pathlib import Path
from tempfile import NamedTemporaryFile
from threading import Lock

from pydantic import TypeAdapter

from proofflow_agent.checkpoint.models import RunCheckpoint


type History = tuple[RunCheckpoint, ...]
_HISTORY_JSON = TypeAdapter(History)


class CheckpointConflict(Exception):
    """A revision was skipped or already holds a different snapshot."""


class CheckpointStore(ABC):
    @abstractmethod
    def save(self, checkpoint: RunCheckpoint) -> None:
        """Append the next revision, or accept an identical retry."""

    @abstractmethod
    def history(self, run_id: str) -> History:
        """Return an independent snapshot of the ordered history for a run."""

    def load(self, run_id: str) -> RunCheckpoint | None:
        history = self.history(run_id)
        return history[-1] if history else None


def _append(history: History, checkpoint: RunCheckpoint) -> History:
    if checkpoint.revision == len(history) + 1:
        return (*history, checkpoint)
    if checkpoint.revision <= len(history) and history[checkpoint.revision - 1] == checkpoint:
        return history
    raise CheckpointConflict(f"Invalid checkpoint revision {checkpoint.revision}")


class MemoryCheckpointStore(CheckpointStore):
    def __init__(self) -> None:
        self._runs: dict[str, History] = {}
        self._lock = Lock()

    def history(self, run_id: str) -> History:
        with self._lock:
            return tuple(snapshot.model_copy(deep=True) for snapshot in self._runs.get(run_id, ()))

    def save(self, checkpoint: RunCheckpoint) -> None:
        with self._lock:
            history = self._runs.get(checkpoint.run_id, ())
            self._runs[checkpoint.run_id] = _append(history, checkpoint.model_copy(deep=True))


class JsonCheckpointStore(CheckpointStore):
    """Local store with one JSON history per run and writes serialized within the process."""

    _lock = Lock()

    def __init__(self, directory: Path) -> None:
        self._directory = directory.resolve()
        self._directory.mkdir(parents=True, exist_ok=True)

    def _path(self, run_id: str) -> Path:
        filename = sha256(run_id.encode("utf-8")).hexdigest()
        return self._directory / f"{filename}.json"

    @staticmethod
    def _read(path: Path) -> History:
        try:
            return _HISTORY_JSON.validate_json(path.read_bytes())
        except FileNotFoundError:
            return ()

    def history(self, run_id: str) -> History:
        with self._lock:
            return self._read(self._path(run_id))

    def discard(self, run_id: str) -> None:
        """Remove only the acknowledged run in this worker's private directory."""
        with self._lock:
            self._path(run_id).unlink(missing_ok=True)

    def save(self, checkpoint: RunCheckpoint) -> None:
        path = self._path(checkpoint.run_id)
        with self._lock:
            history = self._read(path)
            updated = _append(history, checkpoint)
            if updated is history:
                return
            atomic_write(path, _HISTORY_JSON.dump_json(updated, indent=2))


def atomic_write(path: Path, content: bytes) -> None:
    temporary = NamedTemporaryFile(dir=path.parent, suffix=".tmp", delete=False)
    pending = Path(temporary.name)
    try:
        with temporary:
            temporary.write(content)
            temporary.flush()
            os.fsync(temporary.fileno())
        pending.replace(path)
    finally:
        pending.unlink(missing_ok=True)
