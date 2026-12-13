# OCR、调查与复核

启用 MySQL 工单、持久附件存储和 V001–V009 迁移。Java 使用
`PROOFFLOW_WORKER_TENANT` 固定租户，OCR 与调查 Worker 均使用独立于员工的
`PROOFFLOW_WORKER_TOKEN` 进行 Bearer 认证。未配置令牌时拒绝访问。
这些配置针对一个租户，其他租户不会被该 Worker 领取。

MinIO 写入成功后，新附件的元数据与 EXTRACT_EVIDENCE 任务同事务提交。
存量附件不回填。识别过程中使用不可变附件 ID，任务 ID 也是本次文本提取的版本 ID。
同一任务重新领取时保留版本 ID，递增 jobVersion。

| 方法和路径 | 输入 | 返回 |
| --- | --- | --- |
| POST /internal/v1/ocr-jobs/claim | 无 | 200 返回 jobId、jobVersion、evidenceVersionId，空队列返回 204 |
| GET /internal/v1/ocr-jobs/{jobId}/content | X-Job-Version 请求头 | 200 返回原始字节、Content-Type 和 X-Evidence-Version-Id |
| POST /internal/v1/ocr-jobs/{jobId}/complete | JSON 含 jobVersion、evidenceVersionId、text | 204 已提交，400 输入不合法 |
| GET /api/v1/cases/{caseId}/evidence-extractions | 员工凭据 | 返回 evidenceId、state 组成的列表 |

OCR 租约有效期 120 秒，过期、重复、错误版本或不属于当前租户返回 409。
text 是不超过 512000 字节的非空 UTF-8 文本，明确传 null 代表不可读，标记 FAILED。
临时故障不提交，等待租约回收。状态从 QUEUED 到 RUNNING，最终为 SUCCEEDED 或 FAILED。

同一工单存在未处理任务时，手动发起新调查返回 409 EXTRACTION_PENDING。
最后一个任务结束后，有新增可读版本时自动创建一次调查，后续上传可生成新快照。
不可读附件不参与报告，需人工检查。全部不可读时不自动发起调查。
调查和复核协议见 [调查 Worker](investigation-worker.md) 与 public.yaml。

在 Windows 上执行 `./tests/integration/ocr_review.ps1` 可启动本地 HTTP 集成验证。
使用 H2 MySQL 模式、内存对象存储、真实 Windows OCR 和规则调查 Worker。
需要两个 Python 模块所在的 apps/agent-service 下已有同步的 .venv。
分支尚未合并时通过 -OcrDir、-AgentDir 分别传入两个服务目录。测试不调用外部模型。
