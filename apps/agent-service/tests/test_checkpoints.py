from pathlib import Path

import pytest

from proofflow_agent.checkpoint.models import RunCheckpoint, ToolStep
from proofflow_agent.checkpoint.store import CheckpointConflict, CheckpointStore, JsonCheckpointStore, MemoryCheckpointStore
from proofflow_agent.schemas.report import RunErrorCode, RunStatus
from proofflow_agent.tools.models import (
    EvidenceVersion,
    ReadEvidenceOutput,
    ToolErrorCode,
    ToolName,
)


@pytest.fixture(params=["memory", "json"])
def store(request: pytest.FixtureRequest, tmp_path: Path) -> CheckpointStore:
    if request.param == "memory":
        return MemoryCheckpointStore()
    return JsonCheckpointStore(tmp_path)


def read_snapshot(run_id: str, revision: int) -> RunCheckpoint:
    return RunCheckpoint(
        run_id=run_id,
        revision=revision,
        status=RunStatus.RUNNING,
        step=ToolStep(
            name=ToolName.READ_EVIDENCE,
            arguments={"evidenceId": "order-1", "version": 2},
            result=ReadEvidenceOutput(
                evidence=EvidenceVersion(
                    evidence_id="order-1",
                    version=2,
                    evidence_version_id="order-1-v2",
                    filename="order.txt",
                ),
                text="SN123",
            ),
        ),
    )


def test_retries_keep_ordered_history_and_separate_runs(store: CheckpointStore) -> None:
    assert store.load("run-1") is None
    start = RunCheckpoint(run_id="run-1", revision=1, status=RunStatus.RUNNING)
    read = read_snapshot("run-1", 2)
    store.save(start)
    store.save(read)
    store.save(start)
    store.save(read)
    store.save(RunCheckpoint(run_id="run-2", revision=1, status=RunStatus.QUEUED))

    assert store.history("run-1") == (start, read)
    assert store.load("run-1") == read
    assert len(store.history("run-2")) == 1

    with pytest.raises(CheckpointConflict):
        store.save(read_snapshot("run-1", 4))
    with pytest.raises(CheckpointConflict):
        store.save(read_snapshot("run-1", 1))


def test_saved_snapshots_are_independent_of_inputs_and_reads(store: CheckpointStore) -> None:
    snapshot = read_snapshot("run-1", 1)
    store.save(snapshot)
    assert snapshot.step is not None
    snapshot.step.arguments["version"] = 9

    loaded = store.load("run-1")
    assert loaded is not None and loaded.step is not None
    assert loaded.step.arguments["version"] == 2
    loaded.step.arguments["version"] = 8
    assert store.load("run-1") == read_snapshot("run-1", 1)


def test_json_store_restores_typed_steps_after_reopen(tmp_path: Path) -> None:
    run_id = "../test/run"
    store = JsonCheckpointStore(tmp_path)
    read = read_snapshot(run_id, 1)
    failure = RunCheckpoint(
        run_id=run_id,
        revision=2,
        status=RunStatus.FAILED,
        error_code=RunErrorCode.TOOL_ERROR,
        step=ToolStep(
            name=ToolName.GET_CASE,
            arguments={},
            error_code=ToolErrorCode.TOOL_UNAVAILABLE,
        ),
    )
    store.save(read)
    store.save(failure)

    restored = JsonCheckpointStore(tmp_path).history(run_id)
    assert restored == (read, failure)
    assert restored[0].step is not None and isinstance(restored[0].step.result, ReadEvidenceOutput)
    assert len(list(tmp_path.glob("*.json"))) == 1


def test_failed_json_replace_preserves_previous_revision(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    store = JsonCheckpointStore(tmp_path)
    original = read_snapshot("run-1", 1)
    store.save(original)

    def fail_replace(self: Path, target: Path) -> Path:
        raise OSError("replace failed")

    with monkeypatch.context() as patch:
        patch.setattr(Path, "replace", fail_replace)
        with pytest.raises(OSError, match="replace failed"):
            store.save(read_snapshot("run-1", 2))

    assert store.history("run-1") == (original,)
    assert not list(tmp_path.glob("*.tmp"))
