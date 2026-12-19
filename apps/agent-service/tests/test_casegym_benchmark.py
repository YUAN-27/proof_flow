import json
import subprocess
import sys
from pathlib import Path


ROOT = Path(__file__).resolve().parents[3]


def run_suite(*args: str):
    return subprocess.run(
        [sys.executable, "-m", "examples.casegym.benchmark", "--strict", *args],
        cwd=ROOT, capture_output=True, encoding="utf-8",
    )


def test_builtin_cases_pass_with_weighted_coverage():
    result = run_suite()
    assert result.returncode == 0, result.stdout or result.stderr
    output = json.loads(result.stdout)
    summary = output["summary"]
    assert summary["passed"] == summary["cases"] == len(list((ROOT / "examples/casegym/cases").glob("*.json")))
    for metric in ("claims", "sources", "gaps", "citations"):
        assert summary[metric]["rate"] == 1
    assert summary["sources"]["total"] == summary["claims"]["total"]
    assert summary["unscored"] == summary["forbidden_claims"] == 0


def test_strict_reports_misses_without_claiming_vacuous_compliance():
    result = run_suite("--context-tokens", "1025", "--reserve-tokens", "1024")
    assert result.returncode == 1
    output = json.loads(result.stdout)
    assert output["summary"]["citations"]["rate"] is None
    assert output["summary"]["claims"]["rate"] == 0
    assert any(row["score"]["expected_claims"]["missing"] for row in output["results"])


def test_strict_rejects_wrong_source_even_when_every_reference_was_read(tmp_path):
    case = json.loads((ROOT / "examples/casegym/cases/serial-revised-label.json").read_text(encoding="utf-8"))
    sources = case["expected_sources"]
    sources[case["expected_claims"][0]] = sources[case["expected_claims"][1]]
    path = tmp_path / "swapped.json"
    path.write_text(json.dumps(case), encoding="utf-8")
    result = run_suite("--cases", str(tmp_path))
    assert result.returncode == 1
    output = json.loads(result.stdout)
    assert output["summary"]["citations"]["rate"] == 1
    assert output["summary"]["sources"]["matched"] == 2
    assert output["results"][0]["score"]["expected_sources"]["missing"] == [case["expected_claims"][0]]

    sources[case["expected_claims"][0]][0]["version"] = 1
    path.write_text(json.dumps(case), encoding="utf-8")
    assert run_suite("--cases", str(tmp_path)).returncode == 2


def test_empty_suite_is_an_input_error(tmp_path):
    result = run_suite("--cases", str(tmp_path))
    assert result.returncode == 2 and "No CaseGym cases" in result.stderr
