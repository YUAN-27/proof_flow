"""Poll Java for one investigation at a time. Java owns lease expiry and completion."""

import argparse
import asyncio
import logging
import os
from pathlib import Path
from uuid import UUID

import httpx
from pydantic import AwareDatetime, ValidationError

from proofflow_agent.adapters.deepseek import DeepSeekMessages
from proofflow_agent.checkpoint.decisions import RecordedModel
from proofflow_agent.adapters.java_http import JavaHttpTools, LeaseLost, retryable_request
from proofflow_agent.checkpoint.models import ToolStep
from proofflow_agent.checkpoint.store import CheckpointConflict, JsonCheckpointStore, MemoryCheckpointStore
from proofflow_agent.context.builder import ContextBudget, ContextBuilder
from proofflow_agent.planner.model import ModelPolicy, ModelProvider
from proofflow_agent.planner.evidence import EvidencePlanner
from proofflow_agent.runtime.investigation import InvestigationRuntime, RunResult
from proofflow_agent.schemas.report import AgentModel, EvidenceSetVersion, PositiveVersion, RunErrorCode
from proofflow_agent.tools.models import GetCaseOutput, ListEvidenceOutput, ReadEvidenceOutput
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


def _trace(steps: tuple[ToolStep, ...], *, model_enabled: bool) -> dict[str, object]:
    """Project only completed reads, including replayed steps. Never publish raw tool payloads."""
    results = [step.result for step in steps]
    if (len(results) < 2 or not isinstance(results[0], GetCaseOutput)
            or not isinstance(results[1], ListEvidenceOutput)):
        raise CheckpointConflict("Missing case or evidence listing")
    reads = []
    for result in results[2:]:
        if not isinstance(result, ReadEvidenceOutput):
            raise CheckpointConflict("Unexpected investigation tool")
        reads.append({"evidenceId": result.evidence.evidence_id, "version": result.evidence.version})
    return {
        "planner": "MODEL" if model_enabled else "RULES",
        "caseVersion": results[0].case.version,
        "evidenceSetVersion": results[1].evidence_set_version,
        "evidenceCount": len(results[1].items),
        "reads": reads,
    }


async def _run_with_heartbeat(
    runtime: InvestigationRuntime, client: httpx.AsyncClient, auth: dict[str, str],
    lease: Lease, interval: float,
) -> RunResult:
    async def heartbeat() -> None:
        while True:
            await asyncio.sleep(interval)
            response = await retryable_request(
                client, "POST", f"{JOBS}/{lease.job_id}/renew", headers=auth,
                json={"runId": str(lease.run_id), "jobVersion": lease.job_version},
            )
            response.raise_for_status()
            if response.status_code != 204:
                raise LeaseLost()

    task = asyncio.create_task(runtime.run(str(lease.run_id), resume=True))
    pulse = asyncio.create_task(heartbeat())
    try:
        await asyncio.wait((task, pulse), return_when=asyncio.FIRST_COMPLETED)
        if pulse.done():
            pulse.result()
        return task.result()
    finally:
        # Cancellation must also stop a blocked GET or a heartbeat in backoff.
        for child in (task, pulse):
            child.cancel()
        await asyncio.gather(task, pulse, return_exceptions=True)


async def work_once(
    client: httpx.AsyncClient, token: str, *, budget: ContextBudget = ContextBudget(),
    checkpoint_dir: Path | None = None, heartbeat_interval: float = 40,
    provider: DeepSeekMessages | None = None,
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
    # Reclaims change the fencing version, not the identity of the frozen inputs.
    journal = None
    model: ModelProvider | None = provider
    if checkpoint_dir is None:
        store = MemoryCheckpointStore()
    else:
        directory = checkpoint_dir / f"{lease.job_id}-{lease.case_id}-{lease.evidence_set_version}"
        store = JsonCheckpointStore(directory)
        if provider is not None:
            journal = RecordedModel(provider, directory / f"{lease.run_id}.decisions.json", provider.model)
            model = journal
    async def progress(steps: tuple[ToolStep, ...]) -> None:
        if len(steps) < 2:
            return
        # Each update contains the full prefix. Don't retry telemetry or delay lease renewal.
        try:
            response = await client.post(
                f"{JOBS}/{lease.job_id}/progress", headers=auth, follow_redirects=False, timeout=1.0,
                json={"runId": str(lease.run_id), "jobVersion": lease.job_version,
                      "trace": _trace(steps, model_enabled=model is not None)},
            )
            if response.status_code == 409:
                raise LeaseLost()
            response.raise_for_status()
        except httpx.HTTPError:
            log.warning("Investigation progress unavailable; continuing with local checkpoint")

    runtime = InvestigationRuntime(
        EvidencePlanner(
            case_id=str(lease.case_id), snapshot=lease.evidence_set_version,
            builder=ContextBuilder(budget), policy=ModelPolicy(model) if model is not None else None,
        ),
        ToolRegistry(tools), store, verifier=ExactVersionVerifier(), on_checkpoint=progress,
    )
    payload: dict[str, object] = {"runId": str(lease.run_id), "jobVersion": lease.job_version}
    try:
        result = await _run_with_heartbeat(runtime, client, auth, lease, heartbeat_interval)
        checkpoint = result.checkpoint
        if checkpoint.report is not None:
            report = checkpoint.report.model_dump(mode="json", by_alias=True)
            steps = tuple(entry.step for entry in store.history(checkpoint.run_id) if entry.step is not None)
            report["trace"] = _trace(steps, model_enabled=model is not None)
            payload["report"] = report
        else:
            payload["errorCode"] = checkpoint.error_code or RunErrorCode.INTERNAL_ERROR
    except LeaseLost:
        log.warning("Lease lost, stopping investigation")
        return False
    except httpx.HTTPError:
        # A failed heartbeat leaves ownership uncertain. Let Java reassign the job.
        raise
    except (CheckpointConflict, ValidationError):
        log.error("Investigation history conflicts with the current plan")
        payload["errorCode"] = RunErrorCode.VERIFICATION_FAILED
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
    if response.status_code == 204 and isinstance(store, JsonCheckpointStore):
        try:
            store.discard(str(lease.run_id))
            if journal is not None:
                journal.discard()
        except OSError:
            log.warning("Could not clean up acknowledged checkpoint")
    return True


async def serve(*, once: bool, budget: ContextBudget = ContextBudget(), llm: bool = False) -> None:
    token = os.environ["PROOFFLOW_WORKER_TOKEN"]
    directory = os.environ.get("PROOFFLOW_CHECKPOINT_DIR")
    checkpoint_dir = Path(directory) if directory else None
    async with (
        httpx.AsyncClient(base_url=os.environ["PROOFFLOW_BUSINESS_URL"], timeout=10) as client,
        httpx.AsyncClient() as inference,
    ):
        provider = DeepSeekMessages.configured(inference) if llm else None
        while True:
            try:
                processed = await work_once(
                    client, token, budget=budget, checkpoint_dir=checkpoint_dir, provider=provider,
                )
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
    parser.add_argument("--llm", action="store_true", help="Send case and evidence data to DeepSeek")
    parser.add_argument("--once", action="store_true")
    parser.add_argument("--context-tokens", type=int, default=ContextBudget().max_tokens)
    parser.add_argument("--reserve-tokens", type=int, default=ContextBudget().reserve_tokens)
    args = parser.parse_args()
    asyncio.run(serve(once=args.once, llm=args.llm, budget=ContextBudget(args.context_tokens, args.reserve_tokens)))
