"""HTTP adapter for the run-scoped Java tool endpoints."""

import asyncio
from collections.abc import Mapping
from uuid import UUID

import httpx
from pydantic import ValidationError

from proofflow_agent.schemas.report import AgentModel
from proofflow_agent.tools.models import (
    GetCaseOutput,
    ListEvidenceOutput,
    ReadEvidenceInput,
    ReadEvidenceOutput,
    RequestEvidenceInput,
    RequestEvidenceOutput,
    RunToolInput,
    ToolError,
    ToolErrorCode,
)


class LeaseLost(Exception):
    """The job has expired or been reassigned. Never complete this attempt."""


async def retryable_request(
    client: httpx.AsyncClient, method: str, path: str, *, headers: Mapping[str, str],
    json: Mapping[str, object] | None = None,
) -> httpx.Response:
    """Only for read-only tools and monotonic renewal. Never retry claim or complete."""
    for delay in (0.1, 0.3, None):
        try:
            response = await client.request(method, path, headers=headers, json=json, follow_redirects=False)
        except httpx.TransportError:
            if delay is None:
                raise
        else:
            if response.status_code == 409:
                raise LeaseLost()
            if delay is None or response.status_code not in (408, 429, 500, 502, 503, 504):
                return response
        await asyncio.sleep(delay)
    raise AssertionError("unreachable")


_PROBLEM_CODES = {
    400: (ToolErrorCode.INVALID_REQUEST,),
    401: (ToolErrorCode.UNAUTHENTICATED,),
    403: (ToolErrorCode.TOOL_FORBIDDEN,),
    404: (ToolErrorCode.RUN_NOT_FOUND, ToolErrorCode.EVIDENCE_VERSION_NOT_FOUND),
    409: (ToolErrorCode.IDEMPOTENCY_CONFLICT, ToolErrorCode.RUN_NOT_WRITABLE),
    503: (ToolErrorCode.TOOL_UNAVAILABLE,),
}


def _problem_code(response: httpx.Response) -> ToolErrorCode:
    allowed = _PROBLEM_CODES.get(response.status_code, ())
    try:
        problem = response.json()
    except ValueError:
        problem = None
    if isinstance(problem, dict):
        for code in allowed:
            if problem.get("code") == code:
                return code
    return allowed[0] if len(allowed) == 1 else ToolErrorCode.TOOL_UNAVAILABLE


def _uuid_path(value: str, name: str) -> str:
    try:
        return str(UUID(value))
    except ValueError:
        raise ToolError(ToolErrorCode.INVALID_REQUEST, f"{name} must be a UUID") from None


def _run_path(request: RunToolInput) -> str:
    return f"/internal/v1/investigation-runs/{_uuid_path(request.run_id, 'run_id')}"


class JavaHttpTools:
    """Uses a caller-owned client configured with the Java base URL and timeouts."""

    def __init__(self, client: httpx.AsyncClient, *, service_token: str,
                 lease_headers: Mapping[str, str] | None = None) -> None:
        if not service_token or not service_token.isascii() or any(char.isspace() for char in service_token):
            raise ValueError("A bearer-safe service credential is required")
        self._client = client
        self._lease_headers = dict(lease_headers or {})
        self._authorization = f"Bearer {service_token}"

    async def _request[ResponseT: AgentModel](
        self,
        response_model: type[ResponseT],
        path: str,
        *,
        method: str = "GET",
        success: tuple[int, ...] = (200,),
        headers: Mapping[str, str] | None = None,
        body: Mapping[str, object] | None = None,
    ) -> ResponseT:
        request_headers = {**self._lease_headers, "Authorization": self._authorization}
        if headers is not None:
            request_headers.update(headers)
        try:
            if method == "GET" and self._lease_headers:
                response = await retryable_request(self._client, method, path, headers=request_headers)
            else:
                response = await self._client.request(
                    method, path, headers=request_headers, json=body, follow_redirects=False
                )
        except httpx.RequestError:
            raise ToolError(ToolErrorCode.TOOL_UNAVAILABLE, "Java tool could not be reached") from None

        if response.status_code not in success:
            raise ToolError(_problem_code(response), f"Java tool returned HTTP {response.status_code}")
        try:
            return response_model.model_validate_json(response.content, by_name=False)
        except ValidationError:
            raise ToolError(ToolErrorCode.TOOL_UNAVAILABLE, "Java tool returned an invalid payload") from None

    async def get_case(self, request: RunToolInput) -> GetCaseOutput:
        return await self._request(GetCaseOutput, f"{_run_path(request)}/case")

    async def list_evidence(self, request: RunToolInput) -> ListEvidenceOutput:
        return await self._request(ListEvidenceOutput, f"{_run_path(request)}/evidence")

    async def read_evidence(self, request: ReadEvidenceInput) -> ReadEvidenceOutput:
        evidence_id = _uuid_path(request.evidence_id, "evidence_id")
        result = await self._request(
            ReadEvidenceOutput,
            f"{_run_path(request)}/evidence/{evidence_id}/versions/{request.version}",
        )
        if (result.evidence.evidence_id, result.evidence.version) != (evidence_id, request.version):
            raise ToolError(ToolErrorCode.TOOL_UNAVAILABLE, "Java tool returned a different evidence version")
        return result

    async def request_evidence(self, request: RequestEvidenceInput) -> RequestEvidenceOutput:
        return await self._request(
            RequestEvidenceOutput,
            f"{_run_path(request)}/evidence-requests",
            method="POST",
            success=(200, 201),
            headers={"Idempotency-Key": str(request.idempotency_key)},
            body={"gapId": request.gap_id, "description": request.description},
        )
