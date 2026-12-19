# CaseGym

[cases/serial-number-missing.json](cases/serial-number-missing.json) 是开发集种子样例，使用合成材料。订单记录包含序列号，包装标签无法辨读，期望调查员保留不确定性并请求清晰照片。

每个病例使用 [case.schema.json](case.schema.json) 校验。`cases/` 还提供已确认的序列号不一致，以及补发件已签收并验收两类合成案例。离线适配器按 run 固定证据快照，读取每份附件选中的版本。评分预期由 CaseGym 保留，工具只返回工单与证据。

在 `apps/agent-service/` 执行 `uv run --locked pytest tests/test_casegym_fixtures.py` 验证全部夹具、版本读取和补证幂等行为。

## 批量评测

在仓库根目录运行以下命令。默认按文件名顺序执行 cases 下的全部 JSON 样例，使用离线规则和引文核验器，不调用模型。

```powershell
uv run --project apps/agent-service --locked python -m examples.casegym.benchmark --strict
```

可用 `--cases` 指定其他样例目录，或用 `--context-tokens` 和 `--reserve-tokens` 调整输入预算。
输出 JSON 的 `results` 逐例记录漏掉的结论、缺口、命中的禁用结论、读取顺序、工具调用次数和耗时。
`summary` 按所有已评分报告中的条目总数计算命中率，分母为零时返回 null。
未生成报告的案例计入 `unscored` 并判为未通过。耗时只包含调查和评分，不包含加载样例。

通过要求是调查成功、预期结论和缺口全部命中、未出现禁用结论，且每条引文均指向已读版本。
样例可用 `expected_sources` 为预期结论指定证据 ID 和版本。带标注的结论还要满足来源集合完全一致，
顺序不限。多引、少引、引用其他已读附件或漏掉结论都会记入 `expected_sources.missing`。
`summary.sources` 按标注结论计数，`summary.citations` 按实际引文计数。来源标注仅用于离线评分。
参见 [铭牌版本修订](cases/serial-revised-label.json)、[订单冲突](cases/serial-conflicting-orders.json)
和 [工具预算耗尽](cases/serial-read-limit.json)。最后一例有 7 份附件，超过 6 次读取上限，应交人工核对。
[补发件验收异常](cases/replacement-unconfirmed-acceptance.json) 区分签收、客服催问和客户实际反馈。
型号正确但试用异常时，报告保留签收引文，并请求人工复核。

这些指标不衡量所有额外结论的真实性。默认输出评测结果后退出，`--strict` 在有未通过案例时返回 1。
空目录、样例无效、案例 ID 重复或预算不合法返回 2。

## 从证据生成报告

在仓库根目录运行以下命令，默认调查序列号照片模糊的工单。可用 `--case` 换成其他案例。

```powershell
uv run --project apps/agent-service --locked python -m examples.casegym.replay --investigate
uv run --project apps/agent-service --locked python -m examples.casegym.replay --investigate --case examples/casegym/cases/serial-number-confirmed-mismatch.json
```

`--investigate` 使用中文售后规则，支持对照订单和实收设备的序列号，以及按补发单号区分签收与验收。只有证据正文中的明确陈述能支持结论。工单标题和描述只用于确定要核查的问题。补证建议留给人工复核，不会向客户发送请求。预期答案只在生成报告后参与评分。

每次调查最多调用 8 次工具。查询工单和证据清单后，最多读取 6 份附件。未读完时仅提示人工核对。快照版本、附件版本或提取记录不一致时，调查以 `VERIFICATION_FAILED` 结束，不发布报告。引文核验检查读取过的版本，语义判断仍需人工复核。

## 真实模型对比

仅在配置好 `PROOFFLOW_LLM_API_KEY` 后显式运行。以下命令会将该合成案例的材料发往
DeepSeek 并产生 API 用量，默认测试和 `--investigate` 不调用模型。

```powershell
uv run --project apps/agent-service --locked python -m examples.casegym.replay --compare-llm --case examples/casegym/cases/serial-alternate-wording.json
```

`rules` 和 `llm` 使用相同快照、预算和引用校验器。后者由模型决定读取次序和原文标注，
并保留售后规则判定。通过 `model_calls` 查看调用次数，比较 `read_order`、`report` 和 `score`。
先检查状态和错误码，失败的运行没有评分。模型模式的中间步骤只记录读取选择，最终步骤记录缺口。
文本命中率衡量与合成样例预期的匹配，引用合规率只验证读取过相应版本，语义仍需人工复核。

## 动态读取与上下文预算

Planner 每次读取后根据尚未解决的问题调整顺序。例如，读到补发件 RP456 的签收记录后，
优先核对同一单号的验收材料。文件名仅用于排序，同分时沿用原快照顺序。
即使已有初步结论，也要继续检查剩余附件，避免漏掉相互矛盾的记录。
`--investigate` 输出的 `read_order` 按读取顺序列出附件 ID 和版本。
`plan` 记录每轮剩余附件数、当前缺口 ID 和下一份要读取的附件 ID。
在冲突样例中，验收缺口先消失，读完回访记录后又出现人工复核缺口。

```powershell
uv run --project apps/agent-service --locked python -m examples.casegym.replay --investigate --case examples/casegym/cases/replacement-conflicting-feedback.json
```

Context Builder 保留工单、提取版本信息以及涉及序列号或补发的完整语句。
每份附件内的重复语句只保留一次，原始 checkpoint 不变。
若完整上下文超过预算，返回 `context-limit` 并交给人工复核，不生成部分结论或补证建议。

Worker 与离线调查均支持 `--context-tokens`（默认 8192）与 `--reserve-tokens`（默认 1024）。
预算作用于送入规则的 JSON。默认按 UTF-8 字节数保守估算，接入具体模型时可通过
`ContextBuilder(count_tokens=...)` 使用该模型的 tokenizer。原始 HTTP 响应和 checkpoint 不受该预算限制。

```powershell
uv run --project apps/agent-service --locked python -m examples.casegym.replay --investigate --context-tokens 4096 --reserve-tokens 512
```

## 回放和评分

在仓库根目录运行：

```powershell
uv run --project apps/agent-service --locked python -m examples.casegym.replay
```

默认样例用相同的工具调用和候选报告运行 Baseline 与开启 Verifier 的模式。示例中一条结论引用了看到列表但未读取的证据，候选引文合规率为 0.5，开启 Verifier 时报告被拒绝。可用 `--case` 与 `--scenario` 指定病例和录制文件。

结论与缺口按 Unicode 规范化、大小写、空白及末尾标点处理后的文本匹配。引文合规率为当前 run 成功读取过的引用数除以总引用数。分母为零时返回 `null`。评分针对候选报告，`report_accepted` 单独记录核验结果。
