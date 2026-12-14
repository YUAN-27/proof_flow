"""Run the same recorded tool calls and candidate report with verification off and on."""

import argparse
import asyncio
import json
import sys
from dataclasses import asdict
from pathlib import Path

# The Agent service's uv project runs from source and is not installed as a package.
HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parents[1] / "apps" / "agent-service"))

from proofflow_agent.adapters.casegym import CaseGymCase, CaseGymTools, load_case
from proofflow_agent.checkpoint.store import MemoryCheckpointStore
from proofflow_agent.planner.baseline import BaselinePlanner, ToolCall
from proofflow_agent.runtime.investigation import InvestigationRuntime
from proofflow_agent.schemas.report import AgentModel, EvidenceReference, InvestigationReport
from proofflow_agent.tools.models import ReadEvidenceOutput, ToolName
from proofflow_agent.tools.registry import ToolRegistry
from proofflow_agent.verifier.citations import ExactVersionVerifier

from .scoring import score_report


class Replay(AgentModel):
    calls: tuple[ToolCall, ...]
    report: InvestigationReport


async def run_replay(case: CaseGymCase, replay: Replay, *, verify: bool) -> dict[str, object]:
    run_id = replay.report.run_id
    checkpoints = MemoryCheckpointStore()
    tools = ToolRegistry(CaseGymTools(case, run_id=run_id))
    planner = BaselinePlanner(replay.calls, lambda _: replay.report.model_copy(deep=True))
    runtime = InvestigationRuntime(
        planner,
        tools,
        checkpoints,
        verifier=ExactVersionVerifier() if verify else None,
        max_tool_steps=len(replay.calls),
    )
    result = await runtime.run(run_id)
    recorded_steps = tuple(
        snapshot.step for snapshot in checkpoints.history(run_id) if snapshot.step is not None
    )
    read_versions = frozenset(
        EvidenceReference(evidence_id=step.result.evidence.evidence_id, version=step.result.evidence.version)
        for step in recorded_steps
        if step.name == ToolName.READ_EVIDENCE and isinstance(step.result, ReadEvidenceOutput)
    )
    return {
        "status": result.checkpoint.status,
        "error_code": result.checkpoint.error_code,
        "report_accepted": result.checkpoint.report is not None,
        "tool_calls": [step.name for step in recorded_steps],
        "candidate_score": asdict(score_report(case, replay.report, read_versions)),
        "unverified_citations": [
            {
                "claim_index": issue.claim_index,
                **issue.reference.model_dump(mode="json"),
            }
            for issue in result.unverified_citations
        ],
    }


async def compare(case: CaseGymCase, replay: Replay) -> dict[str, object]:
    return {
        "case_id": case.case_id,
        "baseline": await run_replay(case, replay, verify=False),
        "verified": await run_replay(case, replay, verify=True),
    }


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--case", type=Path, default=HERE / "cases/serial-number-missing.json")
    parser.add_argument("--scenario", type=Path, default=HERE / "replay-serial-number-missing.json")
    args = parser.parse_args()
    case = load_case(args.case)
    replay = Replay.model_validate_json(args.scenario.read_bytes())
    result = asyncio.run(compare(case, replay))
    output = json.dumps(result, ensure_ascii=False, indent=2)
    sys.stdout.buffer.write(f"{output}\n".encode("utf-8"))


if __name__ == "__main__":
    main()
