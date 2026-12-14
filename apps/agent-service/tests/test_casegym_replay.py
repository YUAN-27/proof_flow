import json
import subprocess
import sys
from pathlib import Path


ROOT = Path(__file__).resolve().parents[3]
SCENARIO = ROOT / "examples/casegym/replay-serial-number-missing.json"


def replay_cli(*arguments: str) -> dict:
    completed = subprocess.run(
        [sys.executable, "-m", "examples.casegym.replay", *arguments],
        cwd=ROOT,
        capture_output=True,
        check=True,
        encoding="utf-8",
    )
    return json.loads(completed.stdout)


def test_investigation_exposes_read_order_and_respects_context_limit() -> None:
    case = ROOT / "examples/casegym/cases/serial-number-confirmed-mismatch.json"
    output = replay_cli("--investigate", "--case", str(case))
    assert output["read_order"] == [
        {"evidenceId": "order-2", "version": 1},
        {"evidenceId": "photo-2", "version": 2},
    ]
    limited = replay_cli("--investigate", "--context-tokens", "1025", "--reserve-tokens", "1024")
    assert limited["read_order"] == []
    assert limited["report"]["gaps"][0]["id"] == "context-limit"
    assert not limited["report"]["claims"]


def test_late_contradiction_reopens_the_parcel_question():
    case = ROOT / "examples/casegym/cases/replacement-conflicting-feedback.json"
    output = replay_cli("--investigate", "--case", str(case))
    plan = output["plan"]
    assert plan[1]["gap_ids"] == ["accepted-RP456"]
    assert plan[1]["next_evidence_id"] == "chat-RP456"
    assert plan[2]["gap_ids"] == [] and plan[2]["remaining"] == 3
    assert plan[-1] == {"remaining": 0, "gap_ids": ["review-RP456"], "next_evidence_id": None}
    assert output["score"]["forbidden_claims_found"] == []
    assert output["score"]["expected_gaps"]["recall"] == 1


def test_replay_compares_identical_inputs_with_and_without_the_verifier() -> None:
    result = replay_cli()
    baseline, verified = result["baseline"], result["verified"]

    assert baseline["status"] == "SUCCEEDED" and baseline["report_accepted"]
    assert verified["status"] == "FAILED" and not verified["report_accepted"]
    assert verified["error_code"] == "VERIFICATION_FAILED"
    assert baseline["tool_calls"] == verified["tool_calls"] == ["get_case", "list_evidence", "read_evidence"]
    assert baseline["candidate_score"] == verified["candidate_score"]
    assert verified["unverified_citations"] == [
        {"claim_index": 1, "evidence_id": "photo-1", "version": 1}
    ]

    score = baseline["candidate_score"]
    assert score["expected_claims"]["recall"] == 1.0
    assert not score["expected_claims"]["missing"]
    assert score["forbidden_claims_found"] == ["实收设备的序列号已确认与订单不符"]
    assert score["expected_gaps"]["recall"] == 1.0
    assert score["citations_read"] == 1
    assert score["citations_total"] == 2
    assert score["citation_compliance"] == 0.5


def test_replay_reports_null_citation_rate_when_the_report_has_no_claims(tmp_path: Path) -> None:
    scenario = json.loads(SCENARIO.read_text(encoding="utf-8"))
    scenario["report"]["claims"] = []
    path = tmp_path / "no-claims.json"
    path.write_text(json.dumps(scenario), encoding="utf-8")

    verified = replay_cli("--scenario", str(path))["verified"]
    assert verified["status"] == "SUCCEEDED"
    assert verified["candidate_score"]["citation_compliance"] is None
    assert verified["candidate_score"]["expected_claims"]["recall"] == 0
