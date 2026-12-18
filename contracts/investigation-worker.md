# Investigation Worker HTTP 契约

Java 使用 `proofflow.cases.repository=mysql` 和 V001–V010 迁移。服务端的
`PROOFFLOW_WORKER_TENANT` 固定一个租户，Worker 无权指定租户。两端从环境读取同一
`PROOFFLOW_WORKER_TOKEN`（至少 32 位随机 Bearer 安全字符），不得复用员工凭证。
Java 未配置令牌时返回 401，未配置租户时返回 503。跨主机访问使用 HTTPS。

Worker 配置 `PROOFFLOW_BUSINESS_URL` 为 Java 服务根地址，在 `apps/agent-service` 运行
`uv run --locked python -m proofflow_agent.runtime.worker`。加 `--once` 只轮询一次。
空队列等待 2 秒，HTTP 超时为 10 秒。默认使用内存 checkpoint。指定 `PROOFFLOW_CHECKPOINT_DIR` 可在同一本地目录恢复只读调查。

## 领取与读取

所有请求均带 `Authorization: Bearer <service-token>`。路径前缀为 `/internal/v1`。

1. `POST /investigation-jobs/claim` 无请求体。204 代表空队列，200 返回
   `jobId, jobVersion, leaseUntil, caseId, runId, evidenceSetVersion`。
   ID 为 UUID，版本为整数，截止时间为 UTC ISO 8601。每次领取获得 120 秒租约。
2. 以下三个 GET 都必须带 `X-Job-Id` 和 `X-Job-Version`。租约过期、版本过旧或 run 不匹配返回 409。
   - `/investigation-runs/{runId}/case` 返回 case 和 evidenceSetVersion。工单元数据按读取时取值。
   - `/investigation-runs/{runId}/evidence` 返回 evidenceSetVersion 和 items，每项包含
     evidenceId、version、evidenceVersionId 和 filename。
   - `/investigation-runs/{runId}/evidence/{evidenceId}/versions/{version}` 返回 evidence 和 text。
     只能读取调查创建时锁定的提取版本，其他版本返回 404。

## 运行进度

先应用 V010，更新工作台和 Java，最后更新 Worker。
`POST /investigation-jobs/{jobId}/progress` 提交 `jobVersion`、`runId` 和 `trace`。
Worker 在保存证据清单与每次读取的 checkpoint 后，上报当前已完成的全部读取。
trace 沿用 InvestigationTrace，仅包含规划模式、工单版本、证据集版本、清单总数及有序证据版本。

204 表示已接收或重复。迟到的短前缀不会覆盖较新记录。前缀冲突或快照不符返回 400。
租约失效返回 409，Worker 停止本轮执行。上报不续租，网络错误不阻止最终报告提交。
员工查询调查列表或详情时，仅 RUNNING 可含 progress。任务被重新领取或结束时清空，
调查完成后以报告中的 trace 为准。运行中的读取不代表最终引用。

## 续租

`POST /investigation-jobs/{jobId}/renew` 提交 JSON 字段 `jobVersion` 和 `runId`。
服务端检查租户、任务类型、run、状态、版本和截止时间。204 表示租约至少延至请求处理时刻后
120 秒，版本保持不变。延迟或重复的心跳不会缩短租约。建议每 40 秒发送一次。
400 表示参数错误，409 表示已失去租约。Worker 应停止本次执行，不再提交结果。
过期任务只能由新的 claim 接管。先部署续租接口，再启用新版 Worker。

## 完成

`POST /investigation-jobs/{jobId}/complete` 使用 JSON。必须提交 jobVersion 和 runId，另选一项。

- report 使用 InvestigationReport 的 camelCase JSON，包含 runId、version、claims、gaps 和 actions。
  每条 claim 都要引用当前快照内的 evidenceId 和 version。补证建议仅供人工审核。
  新 Worker 在核验通过后从 checkpoint 提取可选的 trace，记录规划模式、工单版本、
  证据集版本、清单总数和按执行顺序排列的证据引用。恢复任务沿用已保存的读取结果。
  不传工具原文、提示词或模型回复。Java 在写入报告前核对快照、读取范围和引文覆盖。
  旧报告可以没有 trace。部署时先更新工作台和 Java，再更新 Worker。
- errorCode 取 TOOL_ERROR、VERIFICATION_FAILED 或 INTERNAL_ERROR。

204 表示任务与调查状态已在同一事务提交，400 表示内容不合法，409 表示租约失效或已完成。
提交响应丢失时禁止追加失败结果。未提交的任务到期后可重新领取，沿用原 run 和证据快照。
Planner 最多读取 6 份附件，超出预算时只返回人工复核缺口。

## 跨语言验证

设置 `PROOFFLOW_TEST_AGENT_DIR` 为含有已安装依赖的 .venv 的 apps/agent-service 绝对路径。
在 Java 的 apps/business-api 目录运行 `mvn "-Dtest=WorkerHttpTest" test`。
测试启动本地随机端口的 Spring 服务并调用 Python Worker。默认使用 H2 MySQL 模式，
如设置了 PROOF_FLOW_TEST_MYSQL_URL 则仅应指向专用测试库。
