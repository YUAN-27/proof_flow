import asyncio
from pathlib import Path

import pytest

from proofflow_agent.adapters.casegym import CaseGymTools, FixtureEvidence, load_case
from proofflow_agent.checkpoint.store import MemoryCheckpointStore
from proofflow_agent.context.builder import ContextBudget, ContextBuilder, utf8_cost
from proofflow_agent.planner.evidence import EvidencePlanner
from proofflow_agent.runtime.investigation import InvestigationRuntime
from proofflow_agent.schemas.report import RunErrorCode
from proofflow_agent.skills.after_sales import relevant_statements
from proofflow_agent.tools.models import (
    CaseSnapshot, EvidenceVersion, ReadEvidenceInput, ReadEvidenceOutput, ToolName,
)
from proofflow_agent.tools.registry import ToolRegistry
from proofflow_agent.verifier.citations import ExactVersionVerifier


CASES = Path(__file__).resolve().parents[3] / "examples/casegym/cases"


def run(case, *, budget=8, builder=None, adapter=CaseGymTools):
    store = MemoryCheckpointStore()
    runtime = InvestigationRuntime(
        EvidencePlanner(builder=builder), ToolRegistry(adapter(case, run_id="test")),
        store, verifier=ExactVersionVerifier(), max_tool_steps=budget,
    )
    result = asyncio.run(runtime.run("test"))
    order = [
        entry.step.arguments["evidenceId"] for entry in store.history("test")
        if entry.step and entry.step.name == ToolName.READ_EVIDENCE
    ]
    return result.checkpoint, order


def test_follow_up_uses_the_new_parcel_number_then_checks_remaining_material():
    case = load_case(CASES / "replacement-conflicting-feedback.json")
    result, order = run(case)
    assert order == ["tracking", "chat-RP456", "misc", "chat-RP4560", "other"]
    assert result.report is not None
    assert [claim.text for claim in result.report.claims] == ["补发件 RP456 已签收"]
    assert [gap.id for gap in result.report.gaps] == ["review-RP456"]


def test_discovered_serial_question_changes_priority_and_filename_cannot_prove_a_fact():
    case = load_case(CASES / "serial-number-missing.json")
    case.title = "售后咨询"
    case.evidence_versions = (
        FixtureEvidence(id="first", version=1, text="订单序列号为 SN123。"),
        FixtureEvidence(id="order", version=1, text="请核对。"),
        FixtureEvidence(id="device", filename="机身序列号为 SN123.pdf", version=2, text="标签模糊。"),
    )
    result, order = run(case)
    assert order == ["first", "device", "order"]
    assert result.report is not None
    assert [claim.text for claim in result.report.claims] == ["订单记录序列号为 SN123"]
    assert [gap.id for gap in result.report.gaps] == ["device-serial"]


@pytest.mark.parametrize("steps", [0, 1, 2, 3])
def test_no_partial_claims_or_external_actions_when_budget_runs_out(steps):
    result, order = run(load_case(CASES / "serial-number-confirmed-mismatch.json"), budget=steps)
    assert len(order) == max(0, steps - 2)
    assert result.report is not None and not result.report.claims and not result.report.actions
    assert result.report.gaps[0].id == "incomplete-snapshot"


def test_budget_includes_metadata_and_reservation_and_never_splits_a_statement():
    case = CaseSnapshot(id="case", title="核对序列号", status="OPEN", version=1)
    item = EvidenceVersion(evidence_id="a", version=3, evidence_version_id="v3", filename="order.pdf")
    read = ReadEvidenceOutput(evidence=item, text="无关说明。" * 500 + "订单序列号为 SN123？订单序列号为 SN999。")
    working = ContextBuilder().build(case, [read], select=relevant_statements)
    assert working is not None
    assert working.reads[0].text == "订单序列号为 SN123?订单序列号为 SN999"
    assert "SN123？" in read.text
    assert working.reads[0].evidence == item and "无关说明" in read.text
    size = utf8_cost(working.model_dump_json(by_alias=True))
    exact = ContextBuilder(ContextBudget(size + 12, 12))
    short = ContextBuilder(ContextBudget(size + 11, 12))
    assert exact.build(case, [read], select=relevant_statements) == working
    assert short.build(case, [read], select=relevant_statements) is None
    custom = ContextBuilder(ContextBudget(10, 1), count_tokens=lambda _: 9)
    assert custom.build(case, [read], select=relevant_statements) == working
    with pytest.raises(ValueError):
        ContextBudget(10, 10)


def test_overflow_cannot_hide_a_contradiction():
    case = load_case(CASES / "serial-number-confirmed-mismatch.json")
    case.evidence_versions += (
        FixtureEvidence(id="extra", version=1, text="订单序列号为 SN888。" + "序列号" * 1000),
    )
    result, _ = run(case)
    assert result.report is not None and not result.report.claims and not result.report.actions
    assert result.report.gaps[0].id == "context-limit"


def test_other_valid_snapshot_entry_is_not_a_valid_answer_to_the_requested_read():
    class WrongEntry(CaseGymTools):
        async def read_evidence(self, request: ReadEvidenceInput) -> ReadEvidenceOutput:
            return await super().read_evidence(ReadEvidenceInput(run_id="test", evidence_id="photo-2", version=2))

    case = load_case(CASES / "serial-number-confirmed-mismatch.json")
    result, order = run(case, adapter=WrongEntry)
    assert order == ["order-2"]
    assert result.error_code == RunErrorCode.VERIFICATION_FAILED and not result.report
