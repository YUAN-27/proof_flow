# CaseGym

[cases/serial-number-missing.json](cases/serial-number-missing.json) 是开发集种子样例，使用合成材料。订单记录包含序列号，包装标签无法辨读，期望调查员保留不确定性并请求清晰照片。

每个病例使用 [case.schema.json](case.schema.json) 校验。`cases/` 还提供已确认的序列号不一致，以及补发件已签收并验收两类合成案例。离线适配器按 run 固定证据快照，读取每份附件选中的版本。评分预期由 CaseGym 保留，工具只返回工单与证据。

在 `apps/agent-service/` 执行 `uv run --locked pytest tests/test_casegym_fixtures.py` 验证全部夹具、版本读取和补证幂等行为。
