import asyncio
from pathlib import Path

from proofflow_agent.adapters.casegym import CaseGymTools, FixtureEvidence, load_case
from proofflow_agent.checkpoint.store import MemoryCheckpointStore
from proofflow_agent.planner.evidence import EvidencePlanner
from proofflow_agent.runtime.investigation import InvestigationRuntime
from proofflow_agent.schemas.report import RunErrorCode
from proofflow_agent.tools.models import ReadEvidenceInput, ReadEvidenceOutput
from proofflow_agent.tools.registry import ToolRegistry
from proofflow_agent.verifier.citations import ExactVersionVerifier


CASES = Path(__file__).resolve().parents[3] / "examples/casegym/cases"


def investigate(tools: CaseGymTools, *, budget: int = 8):
    runtime = InvestigationRuntime(
        EvidencePlanner(), ToolRegistry(tools), MemoryCheckpointStore(),
        verifier=ExactVersionVerifier(), max_tool_steps=budget,
    )
    return asyncio.run(runtime.run("test")).checkpoint


def test_comparison_uses_both_current_sources_even_if_case_title_disagrees() -> None:
    case = load_case(CASES / "serial-number-confirmed-mismatch.json")
    case.evidence_versions[-1].text = "实收设备序列号：SN123。"
    report = investigate(CaseGymTools(case, run_id="test")).report

    assert report is not None
    comparison = next(claim for claim in report.claims if claim.text == "订单与实收设备序列号一致")
    assert {(ref.evidence_id, ref.version) for ref in comparison.citations} == {("order-2", 1), ("photo-2", 2)}


def test_machine_codes_require_affirmative_statements_and_separate_sources() -> None:
    case = load_case(CASES / "serial-alternate-wording.json")
    case.title = "核对机身码"
    case.evidence_versions[0].text = "购买记录显示设备的机身码为 A-123。"
    case.evidence_versions[1].text = "实收设备的机身码是 B-456。"
    report = investigate(CaseGymTools(case, run_id="test")).report
    assert report.claims[-1].text == "订单与实收设备序列号不一致"
    assert {ref.evidence_id for ref in report.claims[-1].citations} == {"receipt", "label"}
    case.evidence_versions[1].text = "实收设备的机身码是 B-456？设备机身码不是 A-123。机身码为 C-789。"
    report = investigate(CaseGymTools(case, run_id="test")).report
    assert [claim.text for claim in report.claims] == ["订单记录序列号为 A-123"]
    assert [gap.id for gap in report.gaps] == ["device-serial"]


def test_signed_and_accepted_parcels_must_be_matched_by_number() -> None:
    case = load_case(CASES / "replacement-delivered-and-accepted.json")
    case.evidence_versions[1].text = "客户确认收到补发件 RP900，型号正确且试用正常。"
    report = investigate(CaseGymTools(case, run_id="test")).report

    assert report is not None
    assert {action.gap_id for action in report.actions} == {"accepted-RP456", "signed-RP900"}


def test_contradictory_acceptance_requires_review_but_keeps_the_delivery_citation() -> None:
    case = load_case(CASES / "replacement-delivered-and-accepted.json")
    case.evidence_versions += (FixtureEvidence(id="complaint", version=1, text="客户确认补发件 RP456，型号不符。"),)
    report = investigate(CaseGymTools(case, run_id="test")).report

    assert report is not None
    assert [claim.text for claim in report.claims] == ["补发件 RP456 已签收"]
    assert [gap.id for gap in report.gaps] == ["review-RP456"]


def test_conflicting_orders_and_uncertain_label_do_not_support_a_comparison() -> None:
    case = load_case(CASES / "serial-number-missing.json")
    case.evidence_versions[1].text = "实收设备序列号为 SN888？"
    case.evidence_versions += (FixtureEvidence(id="other", version=1, text="订单记录序列号为 SN999。"),)
    report = investigate(CaseGymTools(case, run_id="test")).report

    assert report is not None and not report.claims
    assert {gap.id for gap in report.gaps} == {"order-conflict", "device-serial"}


def test_unread_attachments_do_not_turn_into_requests_for_new_evidence() -> None:
    case = load_case(CASES / "serial-number-confirmed-mismatch.json")
    report = investigate(CaseGymTools(case, run_id="test"), budget=3).report

    assert report is not None and not report.actions and not report.claims
    assert report.gaps[0].id == "incomplete-snapshot"


def test_swapped_extraction_with_same_attachment_and_version_is_rejected() -> None:
    class SwappedExtraction(CaseGymTools):
        async def read_evidence(self, request: ReadEvidenceInput) -> ReadEvidenceOutput:
            read = await super().read_evidence(request)
            return ReadEvidenceOutput(
                evidence=read.evidence.model_copy(update={"evidence_version_id": "different"}),
                text=read.text,
            )

    case = load_case(CASES / "serial-number-missing.json")
    result = investigate(SwappedExtraction(case, run_id="test"))
    assert result.error_code == RunErrorCode.VERIFICATION_FAILED and result.report is None
