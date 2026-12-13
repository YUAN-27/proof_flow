"""One private model-decision journal per investigation, alongside the tool history."""

import json
from hashlib import sha256
from pathlib import Path

from pydantic import JsonValue, TypeAdapter, ValidationError

from proofflow_agent.checkpoint.store import atomic_write
from proofflow_agent.planner.baseline import VerificationFailure
from proofflow_agent.planner.model import ModelProvider
from proofflow_agent.schemas.report import AgentModel


class Decision(AgentModel):
    fingerprint: str
    name: str
    arguments: dict[str, JsonValue]


_JOURNAL = TypeAdapter(list[Decision])


class RecordedModel:
    def __init__(self, provider: ModelProvider, path: Path, model: str):
        self._provider = provider
        self._path = path
        self._model = model
        self._position = 0

    async def decide(self, system: str, data: str, tools: list[dict], limit: int) -> tuple[str, dict]:
        request = json.dumps([self._model, system, data, tools, limit], sort_keys=True)
        fingerprint = sha256(request.encode()).hexdigest()
        try:
            entries = _JOURNAL.validate_json(self._path.read_bytes())
        except FileNotFoundError:
            entries = []
        except ValidationError:
            raise VerificationFailure("Unreadable decision history") from None

        if self._position < len(entries):
            decision = entries[self._position]
            if decision.fingerprint != fingerprint:
                raise VerificationFailure("Model input changed during recovery")
        elif self._position == len(entries):
            name, arguments = await self._provider.decide(system, data, tools, limit)
            decision = Decision(fingerprint=fingerprint, name=name, arguments=arguments)
            entries.append(decision)
            atomic_write(self._path, _JOURNAL.dump_json(entries))
        else:
            raise VerificationFailure("Missing previous decision")
        self._position += 1
        return decision.name, decision.arguments

    def discard(self) -> None:
        self._path.unlink(missing_ok=True)
