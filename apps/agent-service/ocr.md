# 本地 OCR Worker

使用 Windows 11 自带的 Windows PowerShell 5.1、WinRT PDF 渲染与 Windows OCR。
需要安装与材料匹配的系统 OCR 语言包。本进程运行在 Windows 主机，Java 和调查 Worker 可运行在其他主机。
不依赖外部识别服务，不将附件写入命令行或日志。

通过环境注入 `PROOFFLOW_WORKER_TOKEN`，与 Java 的租户级 Worker 配置一致。
设置 `PROOFFLOW_BUSINESS_URL` 为 Java 服务根地址，跨主机使用 HTTPS。在仓库根目录运行

```powershell
uv run --project apps/agent-service --locked python -m proofflow_agent.ocr
```

加 `--once` 仅处理一份附件。IDLE 表示队列为空，STALE_CLAIM 表示租约失效，
SUBMITTED 表示已提交识别结果（含不可读），RETRY_PENDING 表示等待 Java 回收租约。

每份附件限 10 MiB，图像上限取 Windows OCR 单边限制且不超过 2400 万像素。
PDF 最多 12 页，按页渲染。单次本地识别最长 75 秒。超出页数、尺寸、文本上限
或未识别出文字时返回不可读，不提交截断正文。超时和临时错误交由服务器回收任务。
中文字符间的空格会被清理，数字与拉丁字符不做猜测替换。复核时请对照原附件确认编号。

在具备系统 OCR 的 Windows 主机上可额外验证真实 PDF 识别。

```powershell
$env:PROOFFLOW_TEST_WINDOWS_OCR = '1'
uv run --project apps/agent-service --locked pytest apps/agent-service/tests/test_ocr_http.py
```
