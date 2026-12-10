"""Tool adapter protocol and validation at the dispatch boundary."""

from collections.abc import Awaitable, Callable, Mapping
from dataclasses import dataclass
from typing import Protocol

from proofflow_agent.schemas.report import AgentModel
from proofflow_agent.tools.models import (
    GetCaseOutput,
    ListEvidenceOutput,
    ReadEvidenceInput,
    ReadEvidenceOutput,
    RequestEvidenceInput,
    RequestEvidenceOutput,
    RunToolInput,
    ToolName,
    ToolOutput,
)


class InvestigationTools(Protocol):
    async def get_case(self, request: RunToolInput) -> GetCaseOutput: ...

    async def list_evidence(self, request: RunToolInput) -> ListEvidenceOutput: ...

    async def read_evidence(self, request: ReadEvidenceInput) -> ReadEvidenceOutput: ...

    async def request_evidence(self, request: RequestEvidenceInput) -> RequestEvidenceOutput: ...


@dataclass(frozen=True, slots=True)
class ToolDefinition:
    input_model: type[AgentModel]
    output_model: type[AgentModel]
    invoke: Callable[[Mapping[str, object]], Awaitable[ToolOutput]]


def _bind[InputT: AgentModel, OutputT: ToolOutput](
    input_model: type[InputT],
    output_model: type[OutputT],
    handler: Callable[[InputT], Awaitable[OutputT]],
) -> ToolDefinition:
    async def invoke(arguments: Mapping[str, object]) -> ToolOutput:
        request = input_model.model_validate(arguments)
        result = await handler(request)
        return output_model.model_validate(result)

    return ToolDefinition(input_model, output_model, invoke)


class ToolRegistry:
    def __init__(self, adapter: InvestigationTools) -> None:
        self._tools = {
            ToolName.GET_CASE: _bind(RunToolInput, GetCaseOutput, adapter.get_case),
            ToolName.LIST_EVIDENCE: _bind(RunToolInput, ListEvidenceOutput, adapter.list_evidence),
            ToolName.READ_EVIDENCE: _bind(
                ReadEvidenceInput, ReadEvidenceOutput, adapter.read_evidence
            ),
            ToolName.REQUEST_EVIDENCE: _bind(
                RequestEvidenceInput, RequestEvidenceOutput, adapter.request_evidence
            ),
        }

    def definition(self, name: ToolName) -> ToolDefinition:
        return self._tools[name]

    async def invoke(self, name: ToolName, arguments: Mapping[str, object]) -> ToolOutput:
        return await self.definition(name).invoke(arguments)
