# ProofFlow 工作台设计规范

## 业务与复用边界

先选售后事件，再核对证据与操作历史，最后阅读带版本引用的调查报告。工单、调查运行、人工复核是三种独立状态。保留工单的 OPEN → IN_REVIEW → CLOSED 流转与并发版本检查。界面不可从筛选结果推断全局数量或自动提交 AI 建议。

| 参考实现 | Vue 落点 | 保留的业务约束 |
| --- | --- | --- |
| Circle main-layout、sidebar、use-mobile | App 与工作台导航 | 桌面可折叠、窄屏收起，保留 staff 和本地凭据两种入口 |
| issue-line、issue-filter-bar | CaseQueue | 44px 行、固定编号、状态图形、标题截断。沿用服务端查询与 25 条分页 |
| mock-data/status、command-palette | StatusMark、CommandPalette | 保留图形和键盘模型。命令只能调用本地显式注册的操作 |
| 上一版 Vue 附件与审计 | CaseEvidencePanel、EvidenceImage、CaseAuditTimeline | 逐项重试、显式上传、预览释放、版本和操作者不可丢失 |
| 调查运行、人工复核 | AI 工作台与 Registry | 读取已有 API。未启用、无数据和请求失败分别展示 |

来源见 [Circle 许可与文件](apps/frontend/THIRD_PARTY.md)、[Linear 视觉参考](https://www.shadcn.io/design/linear/raw)、[shadcn/ui](https://ui.shadcn.com/)。仅复用通用交互与授权代码，不引入 React、Tailwind、外部字体 CDN或第三方品牌。

## 识别、调查与人工复核

- 证据行在文件名下展示识别进度，失败时保留原件入口。AI 分析页签跟踪最新调查，查看历史报告时另行提示。识别未完成时禁用手动发起，网络结果未知时复用同一请求标识。
- 调查列表按每页 5 条展示状态、证据集版本和时间。引文按钮切回证据页，图片预览，PDF 下载。切换详情页签时保留同一调查的复核草稿。
- 人工复核仅在报告与复核版本匹配时开放。通过或需补充必须由人工选择，意见最多 2,000 字。写入冲突或结果未知时先重新加载核对，禁止自动重交。

## 样式契约

- 唯一取值源为 [tokens.css](apps/frontend/src/ui/tokens.css)，公共控件在 [base.css](apps/frontend/src/ui/base.css)。组件用 scoped CSS 组合布局，不新增局部色板。一个语义角色在两个主题同时定义。
- paper 为导航底色，sheet 为阅读面，wash 为悬停，tint 为选中，rule 分隔内容，control 标出输入边界。accent 标记焦点和引用，action 用于当前主要动作，signal 保留给 ProofFlow 勾形。普通文字对比度至少 4.5:1。不可仅靠颜色传达状态。
- 字体按下文 Typography 选择。按 4px 网格留白，控件圆角 6px。仅悬浮层使用阴影。交互 140ms，尊重 reduced motion。
- 桌面侧栏 244px，列表独立滚动，窄屏单栏往返保留筛选与焦点。键盘可达，弹窗 Esc 关闭。Ctrl/⌘ K 打开命令，Ctrl/⌘ B 切换导航。文本输入不拦截普通粘贴。
- 新增页面需覆盖加载、空、失败、长文本和两个主题。附件失败保留其余条目。未提交的附件不可因切换事件丢失。

## Typography

文档语言 zh-CN。明确的英文内容使用 lang="en"，只有英文品牌名允许微调负字距。中文保留自然间距，禁用字体合成。使用 font: var(--type-…) 选择用途，避免单独覆盖字号、字重或行高。

| Token 后缀 | 字号 px / 字重 / 行高 | 用途 |
| --- | --- | --- |
| display | 28 / 600 / 1.35 | 独立展示标题 |
| page | 24 / 600 / 1.4 | 登录和连接入口 |
| section | 18 / 550 / 1.5 | 事件标题 |
| component | 15 / 500 / 1.5 | 模块标题 |
| body | 14 / 400 / 1.65 | 正文和表单说明 |
| control | 14 / 450 / 1.5 | 输入与按钮 |
| nav | 13 / 450 / 1.5 | 导航、命令、报告小节 |
| list | 13 / 400 / 1.5 | 队列、属性、时间线 |
| caption、code | 12 / 400 / 1.5 | 次要说明、等宽编号 |
| reading | 15 / 400 / 1.8 | 长描述、报告与建议 |

工作区（队列、附件、时间线、命令面板、运行记录）统一使用 .workspace-type 与表格数字，保持单行标题截断和完整 title，选中态用底色区分。附件行使用 file 固定行高，编号使用等宽体，金额与日期使用表格数字。阅读区（.reading）文字限宽 42rem，段落相隔 12px，AI 报告保留列表项目符号、10px 条目间距与 20px 小节上边距，长串允许断行，行内代码使用 0.875em 浅底胶囊样式。仅对可信结构使用 .reading 的列表、引用、表格和代码块规则，未引入 Markdown 解析器。Registry 在本地定义 runs → workspace-type、report → reading。新增动态表单必须显式选择工作区排版并复用基础控件。

文字层级使用 --text-primary、--text-secondary、--text-tertiary、--text-disabled、--text-placeholder、--text-accent。正常文字（含 tertiary）在主底色上对比度至少 4.5:1，不靠透明度表达层次；时间戳、版本号、计数、等宽编号与侧栏分组标题统一归属 --text-tertiary，禁用态在双主题均清晰弱化。深色模式启用 -webkit-font-smoothing: antialiased，正文启用 Inter cv05 特性。品牌使用 brand，大面积文字不加粗。

### 字体文件与许可

- [Inter](https://fontsource.org/fonts/inter) 5.3.2 和 [JetBrains Mono](https://fontsource.org/fonts/jetbrains-mono) 5.3.1 指 Fontsource 可变字体包版本，使用 Latin normal WOFF2。两份 OFL 1.1 许可证及版权声明随 [许可目录](apps/frontend/public/font-licenses/) 分发，分发时保留许可。Inter 的 unicode-range 排除中英共用弯引号、破折号与省略号（U+2014、U+2018-2019、U+201C-201D、U+2026），避免西文窄标点抢占中文排版。
- 简体中文优先采用小米 [MiSans VF](https://hyperos.mi.com/font)（4.009）。为遵守 MiSans 许可协议（禁止修改并随公开仓库再分发字体文件），生成的 WOFF2 分包与 misans.css 位于 `.gitignore` 忽略目录 `apps/frontend/src/ui/fonts/misans/`，**不提交至 Git 仓库**。本地开发或私有部署运行 `uv run --with fonttools --with brotli python apps/frontend/scripts/prepare-misans.py` 从官方源生成：将 `wght` 轴 `[330..520]`（Regular 至 Semibold）经 `avar` 光学映射到标准 CSS `400..600` 以对齐 Inter 字重，覆盖 src 源码字表、GB2312 一级字（3,755 字）及常用中文标点共约 3,791 字，按需切分为 22 个 `unicode-range` WOFF2 分包（首包核心 474 字约 155 KiB，其余每包约 60–69 KiB）。
- `src/main.js` 通过 `import.meta.glob('./ui/fonts/misans/misans.css', { eager: true })` 按存在性加载：本地/私有构建自动打入静态资源；公开仓库与 CI 未生成 MiSans 时零报错构建并按 `"PingFang SC", "Microsoft YaHei", "Noto Sans SC", "Noto Sans CJK SC"` 回退。使用 MiSans 部署的站点应在产品声明中注明 MiSans 版权归属。
- 在 Chrome 用 CSS.getPlatformFontsForNode 验证 Inter、JetBrains Mono 与 MiSans 实际命中（覆盖非静态业务常用汉字与中文弯引号，确认不发生双中文字体混排），模拟慢加载比较布局稳定性与行高。基准覆盖原生工单表单和注册的动态报告，没有单独的 Agent 表单。

## 动态内容

只有 src/ui/registry.js 可以映射生成内容的组件。按已知类型逐字段取值，未知类型、字段或错误结构拒绝渲染，展示可读错误。纯文本通过 Vue 插值输出。禁止透传 HTML、CSS、组件名、事件、URL、模板或任意 props。动态内容不注册命令、不提交审核。扩展时同时添加校验、受信任 Vue 组件和拒绝样例。

## 验收

在 apps/frontend 运行 npm run lint 和 npm run build。视觉与交互检查使用固定的模拟数据，覆盖 1440px、390px、键盘操作、双主题、附件重试、AI 引用与异常输入。更新基准图前必须人工核对差异。

回归脚本在 apps/frontend/tests/workspace.cjs。使用已有的 Chrome、Playwright 与 pngjs 运行时，未将测试工具加入项目依赖。进入 apps/frontend，构建后将 NODE_PATH 指向已有测试运行时的 node_modules，将 PF_SNAPSHOTS 设为独立基准目录。首次运行 node tests/workspace.cjs --update 生成候选基准，审阅后运行 node tests/workspace.cjs 比较像素。必须在相同的系统、字体和浏览器环境中比较。脚本拦截全部 API，仅使用合成数据。
