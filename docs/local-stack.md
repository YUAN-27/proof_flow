# Windows 本机持久化联调

Java 在 <http://127.0.0.1:18027/> 同源提供工作台和 API。MySQL 使用 13327，
MinIO 使用 19027，三个端口都只绑定回环地址。两个 Python Worker 向 Java 领取任务。
限单用户本机测试。请使用合成工单，避免把业务数据或密钥上传到测试栈。

## 准备

使用 Windows 11、PowerShell 7.4+、中文 OCR 语言包、JDK 21（设置 `JAVA_HOME`）、
Maven、Node 22.12+、Python 3.12、uv 和 Go（验证版本 1.25.1）。
从仓库根目录运行。首次准备需要下载 MySQL Windows ZIP、编译与 infra/minio/Dockerfile
同版本的 MinIO 并安装项目已有的锁定依赖。请先停止本栈再重新构建。

完整功能合入同一个 checkout 后使用 `$roots = @{}`。分支联调时分别指定
#56 的 Java 和迁移、#57 的前端、#55 的 OCR 和 #54 的 Agent 所在的仓库根目录。
这四个 PR 尚未全部合入时，仅使用 main 无法执行本例。下面按同级 worktree 举例。

```powershell
$parent = "$HOME/.codex/worktrees"
$roots = @{
    ApiRoot   = "$parent/ocr-dispatch/proof_flow"
    WebRoot   = "$parent/investigation-workflow/proof_flow"
    OcrRoot   = "$parent/ocr-worker/proof_flow"
    AgentRoot = "$parent/llm-worker/proof_flow"
}
./scripts/prepare-local.ps1 @roots
./scripts/local-stack.ps1 Start @roots -NoWorkers
./scripts/local-stack.ps1 CopyPassword
```

以 `reviewer` 登录，粘贴后清空剪贴板。首次启动会生成随机凭据，以 Windows 当前用户
的 DPAPI 保护并保存到 `data/local/stack/credentials.clixml`。
保留整个 `data/local/stack`，其中还包含数据库、对象、日志和 checkpoint。
这些内容未纳入 Git，原件和日志没有额外加密。迁移按名称执行，校验已应用文件的摘要。
不要将已有数据库接入此脚本。

## 从上传到复核

先用下面的 PowerShell 生成合成图片，或自行制作相同文字的两张 PNG。保留这两份原件。

```powershell
Add-Type -AssemblyName System.Drawing
foreach ($item in @(@('order','购买记录中写明这台机器的机身码是 ZX802'),@('device','实际收到的机器，铭牌上的机身码为 ZX805'))) {
    $bmp=[Drawing.Bitmap]::new(1500,160)
    $g=[Drawing.Graphics]::FromImage($bmp)
    $g.Clear([Drawing.Color]::White)
    $font=[Drawing.Font]::new('Microsoft YaHei',38)
    $g.DrawString($item[1], $font,[Drawing.Brushes]::Black,20,20)
    $target=Join-Path (Resolve-Path data/local).Path ($item[0]+'.png')
    if (Test-Path -LiteralPath $target) { throw "已存在 $target" }
    $bmp.Save($target,[Drawing.Imaging.ImageFormat]::Png)
    $font.Dispose()
    $g.Dispose()
    $bmp.Dispose()
}
```

1. 在工作台创建工单，描述填写“核实订单和实收设备的序列号是否一致”，上传
   `data/local/order.png` 和 `data/local/device.png`，记下工单 UUID。
2. 在当前进程通过密钥管理器提供 `PROOFFLOW_LLM_API_KEY`，运行
   `./scripts/local-stack.ps1 Workers @roots -Llm`。等两张图片都上传再启动 Worker，
   可以在同一轮调查中核对两份原件。
3. 等待两次 OCR 成功，展开报告，确认 ZX802 与 ZX805 不一致并检查两条引用，
   人工提交通过。下面的检查只读取指定工单，比较原件字节、OCR 状态、两份引用、
   报告版本和复核人。每次提示密码时使用 CopyPassword 取得的密码。

```powershell
$env:PROOFFLOW_SMOKE_URL = 'http://127.0.0.1:18027'
$caseId = Read-Host '合成工单 UUID'
$digest = python tests/integration/local_stack.py $caseId data/local
if ($LASTEXITCODE -ne 0) { throw '首次检查失败' }
./scripts/local-stack.ps1 Restart @roots -Llm
python tests/integration/local_stack.py $caseId data/local --expected $digest
```

## 运行方式

- 常规启动用 `./scripts/local-stack.ps1 Start @roots -Llm`。只有显式选择 `-Llm`
  才会向 DeepSeek Messages API 发送调查上下文（可能含 OCR 文本）并产生费用，
  模型为 `deepseek-flash`。未指定时使用规则策略，不保证产生本例的比较结论。
- `./scripts/local-stack.ps1 Status` 显示受管进程，不代表模型或任务执行成功。
  运行中请勿重复启动。失败后检查 `data/local/stack` 的 api.log 和 mysql.log。
- `./scripts/local-stack.ps1 Stop` 停止受管进程，数据保留。请在任务空闲时停止，
  避免中断模型请求。机器重启后需重新启动并提供密钥。
