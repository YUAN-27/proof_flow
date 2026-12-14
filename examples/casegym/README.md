# CaseGym

[cases/serial-number-missing.json](cases/serial-number-missing.json) 是开发集种子样例，使用合成材料。订单记录包含序列号，包装标签无法辨读，期望调查员保留不确定性并请求清晰照片。

每个病例使用 [case.schema.json](case.schema.json) 校验。`cases/` 还提供已确认的序列号不一致，以及补发件已签收并验收两类合成案例。离线适配器按 run 固定证据快照，读取每份附件选中的版本。评分预期由 CaseGym 保留，工具只返回工单与证据。

在 `apps/agent-service/` 执行 `uv run --locked pytest tests/test_casegym_fixtures.py` 验证全部夹具、版本读取和补证幂等行为。

## 从证据生成报告

在仓库根目录运行以下命令，默认调查序列号照片模糊的工单。可用 `--case` 换成其他案例。

```powershell
uv run --project apps/agent-service --locked python -m examples.casegym.replay --investigate
uv run --project apps/agent-service --locked python -m examples.casegym.replay --investigate --case examples/casegym/cases/serial-number-confirmed-mismatch.json
```

`--investigate` 使用中文售后规则，支持对照订单和实收设备的序列号，以及按补发单号区分签收与验收。只有证据正文中的明确陈述能支持结论。工单标题和描述只用于确定要核查的问题。补证建议留给人工复核，不会向客户发送请求。预期答案只在生成报告后参与评分。

每次调查最多调用 8 次工具。查询工单和证据清单后，最多读取 6 份附件。未读完时仅提示人工核对。快照版本、附件版本或提取记录不一致时，调查以 `VERIFICATION_FAILED` 结束，不发布报告。引文核验检查读取过的版本，语义判断仍需人工复核。

## 回放和评分

在仓库根目录运行：

```powershell
uv run --project apps/agent-service --locked python -m examples.casegym.replay
```

默认样例用相同的工具调用和候选报告运行 Baseline 与开启 Verifier 的模式。示例中一条结论引用了看到列表但未读取的证据，候选引文合规率为 0.5，开启 Verifier 时报告被拒绝。可用 `--case` 与 `--scenario` 指定病例和录制文件。

结论与缺口按 Unicode 规范化、大小写、空白及末尾标点处理后的文本匹配。引文合规率为当前 run 成功读取过的引用数除以总引用数。分母为零时返回 `null`。评分针对候选报告，`report_accepted` 单独记录核验结果。
