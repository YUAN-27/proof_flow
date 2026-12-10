# CaseGym

[cases/serial-number-missing.json](cases/serial-number-missing.json) 是开发集种子样例，使用合成材料。订单记录包含序列号，包装标签无法辨读，期望调查员保留不确定性并请求清晰照片。

每个病例使用 [case.schema.json](case.schema.json) 校验。`cases/` 还提供已确认的序列号不一致，以及补发件已签收并验收两类合成案例。离线适配器按 run 固定证据快照，读取每份附件选中的版本。评分预期由 CaseGym 保留，工具只返回工单与证据。

在 `apps/agent-service/` 执行 `uv run --locked pytest tests/test_casegym_fixtures.py` 验证全部夹具、版本读取和补证幂等行为。

## 回放和评分

在仓库根目录运行：

```powershell
uv run --project apps/agent-service --locked python -m examples.casegym.replay
```

默认样例用相同的工具调用和候选报告运行 Baseline 与开启 Verifier 的模式。示例中一条结论引用了看到列表但未读取的证据，候选引文合规率为 0.5，开启 Verifier 时报告被拒绝。可用 `--case` 与 `--scenario` 指定病例和录制文件。

结论与缺口按 Unicode 规范化、大小写、空白及末尾标点处理后的文本匹配。引文合规率为当前 run 成功读取过的引用数除以总引用数。分母为零时返回 `null`。评分针对候选报告，`report_accepted` 单独记录核验结果。
