# 调查 Worker 的续租与恢复

先部署支持 `POST /internal/v1/investigation-jobs/{jobId}/renew` 的 Java 服务。
在 apps/agent-service 下运行。通过环境提供 `PROOFFLOW_BUSINESS_URL` 和
`PROOFFLOW_WORKER_TOKEN`，凭据与 Java 配置一致。

```powershell
$env:PROOFFLOW_CHECKPOINT_DIR = Join-Path $env:LOCALAPPDATA 'ProofFlow/worker-1'
uv run --locked python -m proofflow_agent.runtime.worker
```

加 `--once` 只领取一次。未设置目录时仅使用内存，重启后从头读取。
使用持久目录时，每个进程使用单独的私有目录，重启时复用同一路径。
JSON 中包含工单、证据原文与报告，限制目录访问，避免放到源码库或同步盘。
服务端确认完成后清理本次运行文件。提交结果不确定或进程中断时保留文件，
若任务由其他机器完成，需按业务保留期限清理原机器上的遗留数据。

## 可选的 DeepSeek 调查

默认采用本地规则。启用前通过运行环境提供 `PROOFFLOW_LLM_API_KEY`，可选配置
`PROOFFLOW_LLM_MODEL`，默认 `deepseek-flash`，不要把凭据写入命令历史或仓库。
Java 与模型使用独立 HTTP 客户端和凭据。

```powershell
uv run --locked python -m proofflow_agent.runtime.worker --llm --once
```

`--llm` 会将工单标题、描述、未读附件文件名和已读证据正文发送到
[DeepSeek Messages API](https://api-docs.deepseek.com/api/create-message/)，按模型用量计费。
正文可能含个人信息，当前没有自动脱敏。仅在获准外发的环境中启用。
模型看不到独立的租约字段或评分答案。每次只接受一个工具调用。
未读完时只能选择待查附件的局部索引或转人工。读完后模型可对原文语句标注序列号、
补发单号与类别。服务端按语句位置核对来源、编号和类别，再绑定证据版本。
规则发现的冲突继续保留。模型不会直接请求客户补证或写入业务数据。

默认工具预算下最多读取六份附件，最多七次推理，单次请求总超时 35 秒。
输入含指令、工具 schema 和材料，按 UTF-8 字节估算，输出上限取预留预算与 2048 的较小值。
预算不足时交人工复核。无效决策返回 VERIFICATION_FAILED，模型服务不可用时返回
INTERNAL_ERROR，不会把规则报告当作模型报告。

开启持久化后，决策日志记录输入指纹、工具名和结构化参数。重启会按顺序复用已落盘的决策，
并再次校验输入和引用。请保持模型、预算与规划模式一致。服务端确认后删除日志。
如果进程在模型响应到达后、日志落盘前退出，该次调用可能重新计费。

## 运行规则

- 领取获得 120 秒租约。每 40 秒以当前 runId 和 jobVersion 续租。租约冲突时取消正在进行的读取，不提交旧结果。
- 读取和续租遇到网络传输错误或 HTTP 408、429、500、502、503、504 时，间隔 0.1 和 0.3 秒重试，单次操作最多请求 3 次。
- 读取重试耗尽后由 Runtime 报告 TOOL_ERROR。续租失败无法确认归属时停止此次执行，等待服务端重新分配。
- 领取和提交均不自动重发。若提交响应丢失，原 Worker 不追加失败提交。只有服务端再次派发同一任务后才按新版本提交。
- 重新领取沿用固定证据快照。按 job、case、证据集版本和 run 隔离文件，领取版本变化不会使历史失效。
  恢复时重新执行只读规划，逐步比对参数并复用已成功读取的内容，重新计算预算与引用，禁止恢复外部写操作。
  若规划顺序、历史版本或结果不一致，返回 VERIFICATION_FAILED。重启时保持相同的规划策略和预算。
- JSON 存储适合单进程本地恢复，不提供跨主机同步。接管节点没有对应历史时会从头调查。

## 验证

```powershell
uv run --locked pytest tests/test_worker_recovery.py tests/test_worker.py
```
