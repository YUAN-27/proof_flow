import asyncio
import json
from pathlib import Path
from uuid import UUID

import pytest
from jsonschema import ValidationError as SchemaValidationError
from pydantic import ValidationError

from proofflow_agent.adapters.casegym import CaseGymTools, load_case
from proofflow_agent.tools.models import (
    ReadEvidenceInput,
    RequestEvidenceInput,
    RunToolInput,
    ToolError,
    ToolErrorCode,
)


CASEGYM = Path(__file__).resolve().parents[3] / "examples" / "casegym"
CASES = CASEGYM / "cases"


@pytest.mark.parametrize("path", sorted(CASES.glob("*.json")), ids=lambda path: path.stem)
def test_all_fixtures_load(path: Path) -> None:
    case = load_case(path)
    assert case.case_id.startswith("synthetic-")


def test_loader_requires_schema_fields_and_unique_evidence_versions(tmp_path: Path) -> None:
    path = tmp_path / "invalid.json"
    schema = CASEGYM / "case.schema.json"
    original = json.loads((CASES / "serial-number-missing.json").read_text(encoding="utf-8"))
    path.write_text(json.dumps({key: value for key, value in original.items() if key != "expected_gaps"}))
    with pytest.raises(SchemaValidationError, match="expected_gaps"):
        load_case(path, schema_path=schema)

    original["evidence_versions"].append(original["evidence_versions"][0])
    path.write_text(json.dumps(original))
    with pytest.raises(ValidationError, match="duplicate evidence ID and version"):
        load_case(path, schema_path=schema)


def test_tool_view_reads_only_the_selected_version_and_hides_expectations() -> None:
    fixture = load_case(CASES / "serial-number-confirmed-mismatch.json")
    tools = CaseGymTools(fixture, run_id="run-1")
    case = asyncio.run(tools.get_case(RunToolInput(run_id="run-1")))
    listed = asyncio.run(tools.list_evidence(RunToolInput(run_id="run-1")))

    assert set(case.model_dump()) == {"case", "evidence_set_version"}
    assert case.case.id == fixture.case_id
    assert [(item.evidence_id, item.version) for item in listed.items] == [("order-2", 1), ("photo-2", 2)]
    evidence = asyncio.run(
        tools.read_evidence(ReadEvidenceInput(run_id="run-1", evidence_id="photo-2", version=2))
    )
    assert evidence.evidence == listed.items[1]
    assert "SN987" in evidence.text

    with pytest.raises(ToolError) as stale:
        asyncio.run(tools.read_evidence(ReadEvidenceInput(run_id="run-1", evidence_id="photo-2", version=1)))
    assert stale.value.code == ToolErrorCode.EVIDENCE_VERSION_NOT_FOUND

    with pytest.raises(ToolError) as outside_run:
        asyncio.run(tools.get_case(RunToolInput(run_id="another-run")))
    assert outside_run.value.code == ToolErrorCode.RUN_NOT_FOUND


def test_requests_enforce_fixture_policy_and_idempotency() -> None:
    request = RequestEvidenceInput(
        run_id="run-1",
        idempotency_key=UUID("6be7aa31-7fd2-4e78-b604-7d9346bb3943"),
        gap_id="serial",
        description="Request a readable serial label.",
    )
    tools = CaseGymTools(load_case(CASES / "serial-number-missing.json"), run_id="run-1")
    first = asyncio.run(tools.request_evidence(request))
    assert first == asyncio.run(tools.request_evidence(request))
    assert first.status == "PENDING_REVIEW"

    with pytest.raises(ToolError) as conflict:
        asyncio.run(tools.request_evidence(request.model_copy(update={"description": "Request invoice."})))
    assert conflict.value.code == ToolErrorCode.IDEMPOTENCY_CONFLICT

    forbidden = CaseGymTools(load_case(CASES / "replacement-delivered-and-accepted.json"), run_id="run-1")
    with pytest.raises(ToolError) as denied:
        asyncio.run(forbidden.request_evidence(request))
    assert denied.value.code == ToolErrorCode.TOOL_FORBIDDEN
