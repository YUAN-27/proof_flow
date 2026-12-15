# ProofFlow 项目结构约定

- 修改前用 `git status --short --branch` 确认当前 checkout。涉及其他分支时，用 `git worktree list` 确认该分支的路径，并在对应 checkout 中工作。
- 可独立运行的服务放在 `apps/`。源码、服务依赖配置和单元测试与各自服务放在一起。
- 共享的 HTTP API 与事件契约放在 `contracts/`。基础设施定义放在 `infra/`，跨服务集成测试放在 `tests/integration/`，开发样例放在 `examples/`。
- 移动服务入口或目录后，核对 README、Makefile、Compose 和 CI 中的路径引用。

## Git Collaboration Rules

- GitHub `main` 分支是项目正式版本的唯一事实来源。
- 开始任务前确认当前分支、工作区状态及远程版本。
- 每个独立开发任务使用独立功能分支。
- 不擅自覆盖未提交的修改。
- 不直接向 `main` 推送代码。
- 创建 PR 前检查与最新 `main` 的差异。
- 遇到合并冲突时分析双方修改意图，不盲目覆盖。
- 合并前执行相关单元测试及集成测试。
- 通过 GitHub PR 和 CI 完成代码交付。
- 禁止未经授权的 `force push`、`reset --hard` 等破坏性操作。

## 前端设计约束

- 修改 apps/frontend 前必须阅读根目录 DESIGN.md，复用 src/ui 基础组件与 Design Tokens，保持双主题、键盘操作和窄屏可用。
- Agent 动态界面只能通过 src/ui/registry.js 的白名单与字段校验。禁止生成或注入任意 HTML、CSS、模板、脚本、事件、动态组件路径或未经校验的 props。不得绕过 Registry。
- UI 变更不得改变业务状态机、证据链、后端契约或 Agent 工作流。交付前运行 lint、build、相关交互和视觉回归检查。

- 排版必须遵守 DESIGN.md 的 Typography 章节。使用 --type-*、--text-* 和本地注册的工作区或阅读变体。禁止组件随意硬编码字号、字重、行高、中文负字距或合成粗体。
- 新增动态内容必须由 Registry 在本地选择排版，Agent 仅提供语义数据。修改字体后核对许可合规（MiSans 本地切片保持 gitignored，不得提交至仓库）、字形实际命中（不混排两套中文字体）、双主题对比、延迟加载和宽/窄屏长文本截图。
