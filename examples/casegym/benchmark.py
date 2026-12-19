"""Run the offline CaseGym suite using the same planner and verifier as replay."""

import argparse
import asyncio
import json
import sys
from dataclasses import asdict
from pathlib import Path
from time import perf_counter

from jsonschema import ValidationError as SchemaError

from .replay import HERE, ContextBudget, investigate, load_case


def ratio(matched: int, total: int) -> dict:
    return {"matched": matched, "total": total, "rate": matched / total if total else None}


def summarize(rows: list[dict]) -> dict:
    scores = [row["score"] for row in rows if row["score"] is not None]

    def coverage(key: str) -> dict:
        matched = sum(len(score[key]["matched"]) for score in scores)
        missing = sum(len(score[key]["missing"]) for score in scores)
        return ratio(matched, matched + missing)

    return {
        "cases": len(rows),
        "passed": sum(row["passed"] for row in rows),
        "unscored": len(rows) - len(scores),
        "claims": coverage("expected_claims"),
        "sources": coverage("expected_sources"),
        "gaps": coverage("expected_gaps"),
        "forbidden_claims": sum(len(score["forbidden_claims_found"]) for score in scores),
        "citations": ratio(sum(score["citations_read"] for score in scores),
                           sum(score["citations_total"] for score in scores)),
        "tool_calls": sum(row["tool_calls"] for row in rows),
        "elapsed_ms": round(sum(row["elapsed_ms"] for row in rows), 3),
    }


async def benchmark(directory: Path, budget: ContextBudget) -> dict:
    paths = sorted(directory.glob("*.json"))
    if not paths:
        raise ValueError(f"No CaseGym cases in {directory}")
    rows = []
    seen = set()
    for path in paths:
        try:
            case = load_case(path, schema_path=HERE / "case.schema.json")
        except (ValueError, SchemaError) as error:
            raise ValueError(f"Invalid CaseGym case: {path.name}") from error
        if case.case_id in seen:
            raise ValueError(f"Duplicate case ID in {path.name}")
        seen.add(case.case_id)
        start = perf_counter()
        result = await investigate(case, budget)
        elapsed = (perf_counter() - start) * 1000
        score = result["score"]
        passed = (
            result["status"] == "SUCCEEDED" and score is not None
            and not score["expected_claims"]["missing"]
            and not score["expected_sources"]["missing"]
            and not score["expected_gaps"]["missing"]
            and not score["forbidden_claims_found"]
            and score["citations_read"] == score["citations_total"]
        )
        rows.append({
            "file": path.name, "case_id": case.case_id, "status": result["status"],
            "error_code": result["error_code"], "passed": passed, "score": score,
            "tool_calls": len(result["tool_calls"]), "read_order": result["read_order"],
            "elapsed_ms": round(elapsed, 3),
        })
    return {"planner": "rules", "budget": asdict(budget), "summary": summarize(rows), "results": rows}


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--cases", type=Path, default=HERE / "cases")
    parser.add_argument("--context-tokens", type=int, default=ContextBudget().max_tokens)
    parser.add_argument("--reserve-tokens", type=int, default=ContextBudget().reserve_tokens)
    parser.add_argument("--strict", action="store_true", help="Exit 1 if any investigation fails its checks")
    args = parser.parse_args()
    try:
        budget = ContextBudget(args.context_tokens, args.reserve_tokens)
        output = asyncio.run(benchmark(args.cases, budget))
    except (ValueError, OSError) as error:
        parser.error(str(error))
    sys.stdout.buffer.write((json.dumps(output, ensure_ascii=False, indent=2) + "\n").encode())
    return int(args.strict and output["summary"]["passed"] != output["summary"]["cases"])


if __name__ == "__main__":
    raise SystemExit(main())
