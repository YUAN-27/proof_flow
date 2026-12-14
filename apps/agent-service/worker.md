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
