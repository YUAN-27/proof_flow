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
    for metric in ("claims", "gaps", "citations"):
        assert summary[metric]["rate"] == 1
    assert summary["unscored"] == summary["forbidden_claims"] == 0


def test_strict_reports_misses_without_claiming_vacuous_compliance():
    result = run_suite("--context-tokens", "1025", "--reserve-tokens", "1024")
    assert result.returncode == 1
    output = json.loads(result.stdout)
    assert output["summary"]["citations"]["rate"] is None
    assert output["summary"]["claims"]["rate"] == 0
    assert any(row["score"]["expected_claims"]["missing"] for row in output["results"])


def test_empty_suite_is_an_input_error(tmp_path):
    result = run_suite("--cases", str(tmp_path))
    assert result.returncode == 2 and "No CaseGym cases" in result.stderr
