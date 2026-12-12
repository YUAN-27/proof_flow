import pytest
from pydantic import ValidationError

from proofflow_agent.schemas.report import EvidenceReference, InvestigationReport


@pytest.fixture
def report_payload() -> dict:
    return {
        "runId": "run-1",
        "version": 1,
        "claims": [
            {
                "text": "The order lists SN123.",
                "citations": [{"evidenceId": "order-1", "version": 1}],
            }
        ],
        "gaps": [{"id": "serial", "description": "Missing readable serial label."}],
        "actions": [
            {
                "type": "request_evidence",
                "gapId": "serial",
                "description": "Ask for a clear label photo.",
            }
        ],
    }


def test_report_round_trip_uses_public_field_names(report_payload: dict) -> None:
    report = InvestigationReport.model_validate(report_payload)

    assert report.claims[0].citations == (EvidenceReference(evidence_id="order-1", version=1),)
    assert report.model_dump(mode="json", by_alias=True) == report_payload


@pytest.mark.parametrize(
    "citations",
    [
        [],
        [{"evidenceId": "order-1"}],
        [{"evidenceId": "order-1", "version": 0}],
        [{"evidenceId": "order-1", "version": True}],
        [{"evidenceId": "order-1", "version": "1"}],
        [{"evidenceId": " ", "version": 1}],
        [{"evidenceId": "order-1", "version": 1}] * 2,
    ],
)
def test_report_requires_distinct_versioned_citations(report_payload: dict, citations: list) -> None:
    report_payload["claims"][0]["citations"] = citations

    with pytest.raises(ValidationError):
        InvestigationReport.model_validate(report_payload)


def test_report_rejects_action_pointing_to_an_unknown_gap(report_payload: dict) -> None:
    report_payload["actions"][0]["gapId"] = "unknown"

    with pytest.raises(ValidationError, match="gap in the report"):
        InvestigationReport.model_validate(report_payload)
