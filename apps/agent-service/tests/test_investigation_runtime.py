import asyncio
from pathlib import Path

import pytest

from proofflow_agent.adapters.casegym import CaseGymTools, load_case
from proofflow_agent.checkpoint.store import CheckpointConflict, MemoryCheckpointStore
from proofflow_agent.planner.baseline import BaselinePlanner, PlannerContext, ToolCall
from proofflow_agent.runtime.investigation import InvestigationRuntime
from proofflow_agent.schemas.report import Claim, EvidenceReference, InvestigationReport, RunErrorCode, RunStatus
from proofflow_agent.tools.models import ToolErrorCode, ToolName
from proofflow_agent.tools.registry import ToolRegistry
from proofflow_agent.verifier.citations import ExactVersionVerifier


CASE = Path(__file__).resolve().parents[3] / "examples/casegym/cases/serial-number-missing.json"
TOOL_CALLS = (
    ToolCall(name=ToolName.GET_CASE),
    ToolCall(name=ToolName.LIST_EVIDENCE),
    ToolCall(name=ToolName.READ_EVIDENCE, arguments={"evidenceId": "order-1", "version": 1}),
)


def make_runtime(
    planner: BaselinePlanner,
    checkpoints: MemoryCheckpointStore,
    *,
    verify: bool,
    max_steps: int = 8,
) -> InvestigationRuntime:
    tools = ToolRegistry(CaseGymTools(load_case(CASE), run_id="run-1"))
    return InvestigationRuntime(
        planner,
        tools,
        checkpoints,
        verifier=ExactVersionVerifier() if verify else None,
        max_tool_steps=max_steps,
    )


@pytest.mark.parametrize(
    ("citation", "verify", "expected_status"),
    [
        (EvidenceReference(evidence_id="order-1", version=1), True, RunStatus.SUCCEEDED),
        (EvidenceReference(evidence_id="order-1", version=2), False, RunStatus.SUCCEEDED),
        (EvidenceReference(evidence_id="order-1", version=2), True, RunStatus.FAILED),
        (EvidenceReference(evidence_id="photo-1", version=1), True, RunStatus.FAILED),
    ],
)
def test_verification_requires_an_exact_successful_read(
    citation: EvidenceReference, verify: bool, expected_status: RunStatus
) -> None:
    def report(context: PlannerContext) -> InvestigationReport:
        return InvestigationReport(
            run_id=context.run_id,
            version=1,
            claims=(Claim(text="The order lists SN123.", citations=(citation,)),),
            gaps=(),
            actions=(),
        )

    checkpoints = MemoryCheckpointStore()
    runtime = make_runtime(BaselinePlanner(TOOL_CALLS, report), checkpoints, verify=verify)
    result = asyncio.run(runtime.run("run-1"))

    assert result.checkpoint.status == expected_status
    assert [snapshot.status for snapshot in checkpoints.history("run-1")] == [
        RunStatus.QUEUED, RunStatus.RUNNING, RunStatus.RUNNING, RunStatus.RUNNING,
        RunStatus.RUNNING, expected_status,
    ]
    if expected_status == RunStatus.FAILED:
        assert result.checkpoint.error_code == RunErrorCode.VERIFICATION_FAILED
        assert result.unverified_citations[0].reference == citation
        assert result.checkpoint.report is None
    else:
        assert result.checkpoint.report is not None
        assert result.unverified_citations == ()


def test_failed_read_is_recorded_and_stops_the_run() -> None:
    stale_read = ToolCall(name=ToolName.READ_EVIDENCE, arguments={"evidenceId": "order-1", "version": 2})
    checkpoints = MemoryCheckpointStore()
    runtime = make_runtime(BaselinePlanner((stale_read,)), checkpoints, verify=True)
    result = asyncio.run(runtime.run("run-1"))

    assert result.checkpoint.error_code == RunErrorCode.TOOL_ERROR
    assert result.checkpoint.step is not None
    assert result.checkpoint.step.error_code == ToolErrorCode.EVIDENCE_VERSION_NOT_FOUND
    assert result.checkpoint.step.result is None


def test_budget_stops_a_plan_and_existing_history_is_preserved() -> None:
    checkpoints = MemoryCheckpointStore()
    runtime = make_runtime(BaselinePlanner(TOOL_CALLS), checkpoints, verify=False, max_steps=1)
    result = asyncio.run(runtime.run("run-1"))

    assert result.checkpoint.error_code == RunErrorCode.INTERNAL_ERROR
    history = checkpoints.history("run-1")
    assert len(history) == 4
    with pytest.raises(CheckpointConflict):
        asyncio.run(runtime.run("run-1"))
    assert checkpoints.history("run-1") == history
