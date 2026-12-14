"""Poll Java for one investigation at a time. Java owns lease expiry and completion."""

import argparse
import asyncio
import logging
import os
from uuid import UUID

import httpx
from pydantic import AwareDatetime

from proofflow_agent.adapters.java_http import JavaHttpTools
from proofflow_agent.checkpoint.store import MemoryCheckpointStore
from proofflow_agent.context.builder import ContextBudget, ContextBuilder
from proofflow_agent.planner.evidence import EvidencePlanner
from proofflow_agent.runtime.investigation import InvestigationRuntime
from proofflow_agent.schemas.report import AgentModel, EvidenceSetVersion, PositiveVersion, RunErrorCode
from proofflow_agent.tools.registry import ToolRegistry
from proofflow_agent.verifier.citations import ExactVersionVerifier


JOBS = "/internal/v1/investigation-jobs"
log = logging.getLogger(__name__)


class Lease(AgentModel):
    job_id: UUID
    job_version: PositiveVersion
    lease_until: AwareDatetime
    case_id: UUID
    run_id: UUID
    evidence_set_version: EvidenceSetVersion


async def work_once(
    client: httpx.AsyncClient, token: str, *, budget: ContextBudget = ContextBudget(),
) -> bool:
    auth = {"Authorization": f"Bearer {token}"}
    response = await client.post(f"{JOBS}/claim", headers=auth, follow_redirects=False)
    if response.status_code == 204:
        return False
    response.raise_for_status()
    lease = Lease.model_validate_json(response.content, by_name=False)
    tools = JavaHttpTools(client, service_token=token, lease_headers={
        "X-Job-Id": str(lease.job_id), "X-Job-Version": str(lease.job_version),
    })
    # Each attempt starts from the pinned snapshot, including after a lease is reclaimed.
    runtime = InvestigationRuntime(
        EvidencePlanner(
            case_id=str(lease.case_id), snapshot=lease.evidence_set_version,
            builder=ContextBuilder(budget),
        ),
        ToolRegistry(tools), MemoryCheckpointStore(), verifier=ExactVersionVerifier(),
    )
    payload: dict[str, object] = {"runId": str(lease.run_id), "jobVersion": lease.job_version}
    try:
        checkpoint = (await runtime.run(str(lease.run_id))).checkpoint
        if checkpoint.report is not None:
            payload["report"] = checkpoint.report.model_dump(mode="json", by_alias=True)
        else:
            payload["errorCode"] = checkpoint.error_code or RunErrorCode.INTERNAL_ERROR
    except Exception as exc:
        log.error("Investigation stopped (%s)", type(exc).__name__)
        payload["errorCode"] = RunErrorCode.INTERNAL_ERROR

    # An ambiguous HTTP outcome must never trigger a second, contradictory completion.
    response = await client.post(
        f"{JOBS}/{lease.job_id}/complete", headers=auth, json=payload, follow_redirects=False,
    )
    if response.status_code == 409:
        log.warning("Discarding stale investigation result")
        return False
    response.raise_for_status()
    return True


async def serve(*, once: bool, budget: ContextBudget = ContextBudget()) -> None:
    token = os.environ["PROOFFLOW_WORKER_TOKEN"]
    async with httpx.AsyncClient(base_url=os.environ["PROOFFLOW_BUSINESS_URL"], timeout=10) as client:
        while True:
            try:
                processed = await work_once(client, token, budget=budget)
            except httpx.HTTPError as exc:
                if once or (isinstance(exc, httpx.HTTPStatusError) and exc.response.status_code < 500):
                    raise
                log.warning("Job API unavailable (%s)", type(exc).__name__)
                processed = False
            if once:
                return
            if not processed:
                await asyncio.sleep(2)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--once", action="store_true")
    parser.add_argument("--context-tokens", type=int, default=ContextBudget().max_tokens)
    parser.add_argument("--reserve-tokens", type=int, default=ContextBudget().reserve_tokens)
    args = parser.parse_args()
    asyncio.run(serve(once=args.once, budget=ContextBudget(args.context_tokens, args.reserve_tokens)))
