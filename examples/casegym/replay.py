"""Replay a scenario or investigate a CaseGym case directly from its evidence."""

import argparse
import asyncio
import json
import sys
from dataclasses import asdict
from pathlib import Path
from uuid import uuid4

import httpx

# The Agent service's uv project runs from source and is not installed as a package.
HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parents[1] / "apps" / "agent-service"))

from proofflow_agent.adapters.deepseek import DeepSeekMessages
from proofflow_agent.adapters.casegym import CaseGymCase, CaseGymTools, load_case
from proofflow_agent.checkpoint.store import MemoryCheckpointStore
from proofflow_agent.context.builder import ContextBudget, ContextBuilder
from proofflow_agent.planner.baseline import BaselinePlanner, Planner, ToolCall
from proofflow_agent.planner.model import ModelPolicy, ModelProvider
from proofflow_agent.planner.evidence import EvidencePlanner, PlanningStep
from proofflow_agent.runtime.investigation import InvestigationRuntime, RunResult
from proofflow_agent.schemas.report import AgentModel, EvidenceReference, InvestigationReport
from proofflow_agent.tools.models import ReadEvidenceOutput, ToolName
from proofflow_agent.tools.registry import ToolRegistry
from proofflow_agent.verifier.citations import ExactVersionVerifier

from .scoring import score_report


class Replay(AgentModel):
    calls: tuple[ToolCall, ...]
    report: InvestigationReport


async def _run(
    case: CaseGymCase, run_id: str, planner: Planner, *, verify: bool, max_steps: int,
) -> tuple[RunResult, list[ToolName], tuple[EvidenceReference, ...]]:
    checkpoints = MemoryCheckpointStore()
    tools = ToolRegistry(CaseGymTools(case, run_id=run_id))
    runtime = InvestigationRuntime(
        planner,
        tools,
        checkpoints,
        verifier=ExactVersionVerifier() if verify else None,
        max_tool_steps=max_steps,
    )
    result = await runtime.run(run_id)
    recorded_steps = tuple(
        snapshot.step for snapshot in checkpoints.history(run_id) if snapshot.step is not None
    )
    read_versions = tuple(
        EvidenceReference(evidence_id=step.result.evidence.evidence_id, version=step.result.evidence.version)
        for step in recorded_steps
        if step.name == ToolName.READ_EVIDENCE and isinstance(step.result, ReadEvidenceOutput)
    )
    return result, [step.name for step in recorded_steps], read_versions


async def investigate(
    case: CaseGymCase, budget: ContextBudget = ContextBudget(), *, provider: ModelProvider | None = None,
) -> dict[str, object]:
    plan: list[PlanningStep] = []
    policy = ModelPolicy(provider) if provider is not None else None
    planner = EvidencePlanner(builder=ContextBuilder(budget), observe=plan.append, policy=policy)
    result, calls, read_versions = await _run(case, str(uuid4()), planner, verify=True, max_steps=8)
    checkpoint = result.checkpoint
    report = checkpoint.report
    return {
        "case_id": case.case_id,
        "status": checkpoint.status,
        "error_code": checkpoint.error_code,
        "tool_calls": calls,
        "plan": [asdict(step) for step in plan],
        "read_order": [ref.model_dump(by_alias=True) for ref in read_versions],
        "report": report.model_dump(mode="json", by_alias=True) if report else None,
        "score": asdict(score_report(case, report, frozenset(read_versions))) if report else None,
    }


async def compare_planners(case: CaseGymCase, budget: ContextBudget) -> dict[str, object]:
    async with httpx.AsyncClient() as client:
        provider = DeepSeekMessages.configured(client)
        baseline = await investigate(case, budget)
        llm = await investigate(case, budget, provider=provider)
        return {
            "case_id": case.case_id, "model": provider.model, "model_calls": provider.calls,
            "rules": baseline, "llm": llm,
        }


async def run_replay(case: CaseGymCase, replay: Replay, *, verify: bool) -> dict[str, object]:
    planner = BaselinePlanner(replay.calls, lambda _: replay.report.model_copy(deep=True))
    result, calls, read_versions = await _run(
        case, replay.report.run_id, planner, verify=verify, max_steps=len(replay.calls),
    )
    return {
        "status": result.checkpoint.status,
        "error_code": result.checkpoint.error_code,
        "report_accepted": result.checkpoint.report is not None,
        "tool_calls": calls,
        "candidate_score": asdict(score_report(case, replay.report, frozenset(read_versions))),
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
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--scenario", type=Path, default=HERE / "replay-serial-number-missing.json")
    mode.add_argument("--compare-llm", action="store_true", help="Compare rules and DeepSeek on this case")
    mode.add_argument("--investigate", action="store_true", help="Read the evidence and generate a verified report")
    parser.add_argument("--context-tokens", type=int, default=ContextBudget().max_tokens)
    parser.add_argument("--reserve-tokens", type=int, default=ContextBudget().reserve_tokens)
    args = parser.parse_args()
    case = load_case(args.case)
    if args.compare_llm:
        result = asyncio.run(compare_planners(case, ContextBudget(args.context_tokens, args.reserve_tokens)))
    elif args.investigate:
        result = asyncio.run(investigate(case, ContextBudget(args.context_tokens, args.reserve_tokens)))
    else:
        replay = Replay.model_validate_json(args.scenario.read_bytes())
        result = asyncio.run(compare(case, replay))
    output = json.dumps(result, ensure_ascii=False, indent=2)
    sys.stdout.buffer.write(f"{output}\n".encode("utf-8"))


if __name__ == "__main__":
    main()
