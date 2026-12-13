"""DeepSeek Messages adapter with a fixed destination and no Java credentials."""

import asyncio
import os

import httpx

from proofflow_agent.planner.baseline import VerificationFailure


class ModelUnavailable(Exception):
    pass


class DeepSeekMessages:
    def __init__(self, client: httpx.AsyncClient, *, token: str, model: str):
        if not token.strip() or not model.strip():
            raise ValueError("Missing DeepSeek credential or model")
        self._client = client
        self._token = token
        self.model = model
        self.calls = 0

    @classmethod
    def configured(cls, client: httpx.AsyncClient) -> "DeepSeekMessages":
        return cls(client, token=os.environ["PROOFFLOW_LLM_API_KEY"],
                   model=os.environ.get("PROOFFLOW_LLM_MODEL", "deepseek-flash"))

    async def decide(self, system: str, data: str, tools: list[dict], limit: int) -> tuple[str, dict]:
        self.calls += 1
        try:
            async with asyncio.timeout(35):
                response = await self._client.post(
                    "https://api.deepseek.com/anthropic/v1/messages",
                    headers={"Authorization": f"Bearer {self._token}", "anthropic-version": "2023-06-01"},
                    json={
                        "model": self.model, "max_tokens": min(2048, limit), "temperature": 0,
                        "thinking": {"type": "disabled"}, "system": system,
                        "messages": [{"role": "user", "content": data}],
                        "tools": tools, "tool_choice": {"type": "any"},
                    },
                    follow_redirects=False, timeout=30,
                )
        except (TimeoutError, httpx.HTTPError):
            raise ModelUnavailable("DeepSeek request failed") from None
        if response.status_code != 200:
            raise ModelUnavailable(f"DeepSeek HTTP {response.status_code}")
        try:
            message = response.json()
            if message["stop_reason"] != "tool_use":
                raise ValueError
            call, = [block for block in message["content"] if block["type"] == "tool_use"]
            if not isinstance(call["input"], dict) or not isinstance(call["name"], str):
                raise ValueError
            return call["name"], call["input"]
        except (KeyError, TypeError, ValueError):
            raise VerificationFailure("Expected exactly one complete model tool call") from None
