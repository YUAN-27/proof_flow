# ProofFlow 前端设计系统（暖纸档案风 · v3）实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 在独立分支 `feat/frontend-design-system`（worktree `.worktrees/frontend-design-system`）中落地 v3 暖纸档案风前端设计系统，建立纯 CSS Design Token 与基础样式层并升级全部 8 个现有 Vue 组件的视觉层级、高密度队列、详情信息顺序、长文本渐进展开、语义化 AI 微光与可访问性，同时保持零新增依赖与零契约改动。

**Architecture:** 新增 `src/styles/tokens.css`（全量实测 WCAG AA 达标变量）与 `src/styles/base.css`（语义重置、原生控件边界与焦点规范、通用基础类），在 `src/main.js` 中按顺序全局加载；现有 8 个 Vue SFC 维持原文件与组件树边界，不引入任何新包装组件、第三方 UI 库或外部字体。

**Tech Stack:** Vue 3.5.13 (`<script setup>`), Vite 7.3.3, ESLint 9.31 (`eslint-plugin-vue` flat/essential), 原生现代 CSS（Custom Properties, Grid, Flexbox, `:not(:disabled)`, `prefers-reduced-motion`）。

**Spec:** `docs/superpowers/specs/2026-12-12-frontend-design-system-design.md`

---

## Global Constraints

- 仅在 `.worktrees/frontend-design-system`（分支 `feat/frontend-design-system`）工作，绝不修改主 checkout `d:\proof_flow`。
- **零新增依赖**：`apps/frontend/package.json` 与 `apps/frontend/package-lock.json` 必须与 `origin/main` 保持完全一致。
- **不修改后端契约与构建配置**：`contracts/`、`Makefile`、`Dockerfile`、`apps/frontend/vite.config.js`、`apps/frontend/eslint.config.js` 零改动。
- **严控组件与代码边界**：不新增除 `tokens.css` / `base.css` 外的任何新组件文件；不向 `apps/frontend/src/` 提交常驻 mock/preview 代码；不为 P2 远期功能编写无法触发的冗余 CSS。
- **对比度与排版硬约束**：`--pf-text-muted: #645F57`（全 8 种浅色表面 ≥ 4.63:1），Hover/Active/Selected-Hover 表面优先 `--pf-text-secondary: #57534C`；控件边框 `--pf-control-border: #888276`（白底 3.82:1）；中文正文 `14.5px`（`0.90625rem`），辅助信息 ≥ `13px`（`0.8125rem`），阅读行宽 `--pf-measure-prose: 42rem`。
- **所有状态同时使用中文文字与语义色彩**；所有 CSS 变量引用均使用合法 `var(--pf-*)` 语法；所有 `:hover`/`:active` 必须带 `:not(:disabled)` 防止覆盖禁用态。
- **每阶段结束必须验证**：`npm --prefix apps/frontend run lint` 与 `npm --prefix apps/frontend run build` 退出码 0、零错误。

## Review Focus

1. **默认 `OPEN` 筛选推进后离列与回焦**：`OPEN` 工单推进至 `IN_REVIEW` 后离开当前队列列表，右侧详情必须保留并提示离列；点击「返回队列」不得报错且焦点必须回退到 `#queue-title`，不自动篡改用户筛选。
2. **建单展开 + 低高度窗口的双滚动条陷阱**：`1440×900` 展开建单或 `< 704px` 矮窗口下，左侧栏绝不能出现两层嵌套滚动条或裁切提交按钮/分页栏。
3. **极端长标题（65535B）与 2000 字描述**：刷新同一工单时（`selected.id` 不变）展开态与阅读位置不得被重置；切换不同工单时（`selected.id` 变化）标题/描述展开态与处理历史 `<details>` 必须自动重置收起。
4. **队列 Hover / Selected / Focus / Disabled 状态覆盖冲突**：选中项悬停必须保持浅蓝系（`--pf-selected-bg-hover`）与内嵌 `3px` 普鲁士蓝条，且不得造成任何 `1px` 布局跳动；禁用按钮绝不响应 Hover。
5. **非默认 AI 态与多建议缺口边界**：`InvestigationReviewPanel` 收到多条指向同一 `gapId` 的 `actions` 时必须全部渲染，未匹配到 `gap.id` 的 `actions` 必须落入兜底分组；旧 `reportVersion` 的 `review` 必须与当前报告区分标注；`prefers-reduced-motion: reduce` 下所有动画完全静止。

---

## File Structure

- **Create**: `apps/frontend/src/styles/tokens.css` — 全部 `--pf-*` 色彩、边框、文字、状态、AI 微光、字体、字阶、间距、圆角、阴影、动效与布局变量。
- **Create**: `apps/frontend/src/styles/base.css` — 基础盒模型与排版重置、原生控件（`button`/`input`/`textarea`/`select`/`summary`/`input[type="file"]`）默认/悬停/按下/聚焦/禁用/只读/错误+聚焦共存样式、通用语义类（`.pf-surface`、`.pf-btn-primary`、`.pf-btn-danger-primary`、`.pf-btn-ghost`、`.pf-badge` 及其语义修饰类、`.pf-notice`、`.pf-muted`、`.pf-field-error`、`.pf-mono`）以及 `prefers-reduced-motion` 全局保护。
- **Modify**: `apps/frontend/src/main.js` — 引入 `./styles/tokens.css` 与 `./styles/base.css`。
- **Modify**: `apps/frontend/src/App.vue` — 移除硬编码全局样式，应用 `86rem` 弹性容器、紧凑顶栏（品牌 `ProofFlow` + 副标 `Investigator`）与低调页脚「连接诊断」。
- **Modify**: `apps/frontend/src/cases/StaffWorkspace.vue` — L1 暖纸档案风居中登录卡与登录后紧凑身份条（与顶栏平滑衔接）。
- **Modify**: `apps/frontend/src/cases/CaseWorkspace.vue` — 单卡化左侧工作区（sticky + 单滚动条 `.is-creating` 切换 + 顶部 `<details>` 折叠建单成功收起/失败保现场）、右侧详情 6 段新顺序（Hero 唯一主按钮 + 终态关闭风险区分、元信息与离列提示、长标题/长描述溢出渐进展开、上提 `data-ai-state="unlinked"` 调查与复核区、附件区、底部默认折叠 `<details :key="selected.id + '-audit'">` 处理历史）。
- **Modify**: `apps/frontend/src/cases/CaseQueue.vue` — 高密度紧凑分隔列表（标题两行截断、零跳动内嵌 `3px` 蓝条选中态、Hover 暖灰、短 ID + 条件 `updatedAt` + 语义状态徽标）、三种清晰空态、向父组件 emit `selected-visible` 同步选中工单是否在当前筛选列表。
- **Modify**: `apps/frontend/src/cases/CaseEvidencePanel.vue` — 淡暖底上传分区、列表行同步展示 8 位短 ID、精致附件分隔与图片预览容器、保留全部校验/进度/404-405 降级逻辑。
- **Modify**: `apps/frontend/src/cases/CaseAuditTimeline.vue` — 暖灰竖线 + 实心圆点时间轴与 `tabular-nums` 等宽时间，向上 emit `count-change` 供折叠摘要可选显示记录数（P1）。
- **Modify**: `apps/frontend/src/runs/InvestigationRunsPanel.vue` — 迁移至新 Token；按 OpenAPI 倒序识别最新运行；各状态低饱和语义徽标；展开态下仅最新 `RUNNING` 条目显示呼吸点；区分首次加载、后台刷新（不清空列表）与请求失败/运行 `FAILED` 文案。
- **Modify**: `apps/frontend/src/review/InvestigationReviewPanel.vue` — 区分 AI 结论区（`--pf-ai-surface` + 细竖线）与人工复核区；校验 `review.reportVersion` 标示历史复核；紧凑非交互引文胶囊 `[前8位·vN]`；按 `action.gapId` 一对多分组关联缺口与补证建议，未匹配归入兜底分组。

---

### Task 1: 建立样式底座（`tokens.css`、`base.css`、`main.js`）与基线准备

**Files:**
- Create: `apps/frontend/src/styles/tokens.css`
- Create: `apps/frontend/src/styles/base.css`
- Modify: `apps/frontend/src/main.js`

**Interfaces:**
- Consumes: Spec Section 4（全部精确 Token 值与交互状态优先级）。
- Produces:
  - 全局 `:root` 变量（`--pf-bg-*`、`--pf-divider-*`、`--pf-control-border*`、`--pf-text-*`、`--pf-accent*`、`--pf-selected-*`、`--pf-focus-ring`、`--pf-disabled-*`、`--pf-readonly-*`、`--pf-warning/info/success/danger-*`、`--pf-danger-action*`、`--pf-ai-prism-1..4`、`--pf-font-*`、`--pf-text-xs..xl`、`--pf-leading-*`、`--pf-measure-prose`、`--pf-space-1..8`、`--pf-radius-*`、`--pf-shadow-*`、`--pf-ease`、`--pf-duration-*`、`--pf-container-max`、`--pf-sidebar-width`）。
  - 通用语义类：`.pf-surface`、`.pf-btn-primary`、`.pf-btn-danger-primary`、`.pf-btn-ghost`、`.pf-badge`（修饰 `.pf-badge--warning` / `.pf-badge--info` / `.pf-badge--success` / `.pf-badge--danger` / `.pf-badge--neutral`）、`.pf-notice`（`.pf-notice--error`、`.pf-notice--warning`）、`.pf-muted`、`.pf-field-error`、`.pf-mono`、`.pf-sr-only`。
  - 动效关键帧：`@keyframes pf-ai-flow`、`@keyframes pf-ai-pulse` 及 `@media (prefers-reduced-motion: reduce)` 停止规则。

- [ ] **Step 1: 确保 worktree 前端依赖就绪并验证基线构建**
  Run: `npm --prefix apps/frontend ci --no-audit --no-fund`（仅当 `apps/frontend/node_modules` 不存在时），然后运行 `npm --prefix apps/frontend run lint` 与 `npm --prefix apps/frontend run build`。
  Expected: 退出码 0，确认修改前基线干净。

- [ ] **Step 2: 创建 `apps/frontend/src/styles/tokens.css`**
  写入 Spec Section 4.1 与 4.2 的全部精确 Token 值（特别确保 `--pf-text-muted: #645F57`、`--pf-control-border: #888276`、`--pf-text-xs: 0.8125rem`、`--pf-measure-prose: 42rem`、`--pf-container-max: 86rem`、`--pf-sidebar-width: 22.5rem`）。

- [ ] **Step 3: 创建 `apps/frontend/src/styles/base.css`**
  编写：
  1. `*, *::before, *::after { box-sizing: border-box; }` 与 `body` 基线排版。
  2. 原生控件样式（`button`、`input:not([type="file"])`、`textarea`、`select`、`input[type="file"]` 及其 `::file-selector-button`、`summary`），严格遵守状态优先级：`Disabled` > `Readonly` > `Selected` > `Error + Focus` > `Focus-visible` > `Active` > `Hover` > `Default`，所有悬停/按下态均带 `:not(:disabled)`。
  3. 通用语义类（`.pf-surface`、`.pf-btn-primary`、`.pf-btn-danger-primary`、`.pf-btn-ghost`、`.pf-badge` + 5 语义色、`.pf-notice`、`.pf-muted`、`.pf-field-error`、`.pf-mono` 带 `font-variant-numeric: tabular-nums`、`.pf-sr-only`）。
  4. `@keyframes pf-ai-flow`、`@keyframes pf-ai-pulse` 与 `@media (prefers-reduced-motion: reduce)` 全局降级。

- [ ] **Step 4: 在 `apps/frontend/src/main.js` 中按顺序引入样式**
  在 `import App from './App.vue'` 之前添加 `import './styles/tokens.css'` 与 `import './styles/base.css'`。

- [ ] **Step 5: 验证 lint、build 与零依赖约束**
  Run: `npm --prefix apps/frontend run lint`、`npm --prefix apps/frontend run build`、`git diff origin/main -- apps/frontend/package.json apps/frontend/package-lock.json`。
  Expected: lint 0 错误，build 退出码 0，package diff 为空。

- [ ] **Step 6: 提交阶段 1（含设计规格书与实施计划）**
  ```bash
  git add docs/superpowers/specs/2026-12-12-frontend-design-system-design.md docs/superpowers/plans/2026-12-12-frontend-design-system.md apps/frontend/src/styles/tokens.css apps/frontend/src/styles/base.css apps/frontend/src/main.js
  git commit -m "style(frontend): add warm paper design tokens and base stylesheet"
  ```

---

### Task 2: 重塑全局外壳、顶栏与登录页（`App.vue`、`StaffWorkspace.vue`）

**Files:**
- Modify: `apps/frontend/src/App.vue`
- Modify: `apps/frontend/src/cases/StaffWorkspace.vue`

**Interfaces:**
- Consumes: Task 1 的 `--pf-*` Token 与 `.pf-surface` / `.pf-btn-primary` / `.pf-btn-ghost` / `.pf-notice` / `.pf-mono` / `.pf-muted`。
- Produces: 统一的 `86rem` 弹性顶栏壳层与紧凑客服身份条，向下挂载 `<CaseWorkspace :staff-credential="credential" />`（props 签名不变）。

- [ ] **Step 1: 改造 `apps/frontend/src/App.vue`**
  - 删除 `<style>` 中与 `base.css` 重复的全局硬编码样式，改为 `<style scoped>` 控制壳层布局。
  - `.app-shell`（`<main>`）设 `max-width: var(--pf-container-max); margin: 0 auto; padding: var(--pf-space-4) var(--pf-space-6) var(--pf-space-8);`（窄屏 padding 收敛至 `var(--pf-space-4)`）。
  - `.app-header` 收敛为紧凑单行顶栏（左侧 `ProofFlow` 主标识 + 低调副标 `Investigator`，底部 `1px solid var(--pf-divider-subtle)`）。
  - 底部「连接诊断」`<details class="diagnostics">` 改为低调页脚条（顶部 `1px solid var(--pf-divider-subtle)`、次要按钮）。

- [ ] **Step 2: 改造 `apps/frontend/src/cases/StaffWorkspace.vue`**
  - 登录表单 `.staff-login` 采用 L1 居中暖纸白表面卡片（`max-width: 24rem; box-shadow: var(--pf-shadow-elevated); border-radius: var(--pf-radius-md); background: var(--pf-bg-surface);`），增加简短副标题说明，登录按钮采用通栏 `.pf-btn-primary`，错误提示用 `.pf-notice.pf-notice--error`。
  - 登录后 `.staff-bar` 紧凑单行呈现（`当前客服` 标签 + 等宽 `staff.actorId` + 次级「退出登录」按钮），消除顶部多余空白堆叠。
  - 完整保留 `checking` / `unavailable` / `legacy` 模式与 `role="status"` / `role="alert"`。

- [ ] **Step 3: 验证 lint 与 build**
  Run: `npm --prefix apps/frontend run lint`、`npm --prefix apps/frontend run build`。
  Expected: 退出码 0，零错误。

- [ ] **Step 4: 提交阶段 2**
  ```bash
  git add apps/frontend/src/App.vue apps/frontend/src/cases/StaffWorkspace.vue
  git commit -m "style(frontend): refine app shell, staff header, and login card"
  ```

---

### Task 3: 升级主工作台、高密度队列、附件与处理历史（`CaseWorkspace.vue`、`CaseQueue.vue`、`CaseEvidencePanel.vue`、`CaseAuditTimeline.vue`）

**Files:**
- Modify: `apps/frontend/src/cases/CaseQueue.vue`
- Modify: `apps/frontend/src/cases/CaseAuditTimeline.vue`
- Modify: `apps/frontend/src/cases/CaseEvidencePanel.vue`
- Modify: `apps/frontend/src/cases/CaseWorkspace.vue`

**Interfaces:**
- Consumes: Task 1 的全部 `--pf-*` Token 与通用语义类；PR #39 / #46 既有的 `caseApi.js` 接口签名。
- Produces:
  - `CaseQueue.vue`: 新增 `@selected-visible` emit（参数为 `boolean | null`：当列表加载完成且存在 `selectedId` 时，上报该工单是否在当前 `items` 中，未选工单或加载中上报 `null`）；保留 `defineExpose({ focusSelection })` 与全部既有 props。
  - `CaseAuditTimeline.vue`: 新增 `@count-change` emit（参数为 `number | null`），保留全部既有 props。
  - `CaseWorkspace.vue`: 仍以无额外业务 props 方式挂载 `<InvestigationRunsPanel />` 与 `<InvestigationReviewPanel />`，在外层 `<details class="investigation-details" data-ai-state="unlinked">` 确立 AI 微光宿主样式契约。

- [ ] **Step 1: 改造 `apps/frontend/src/cases/CaseQueue.vue`**
  - 视觉改造：去除外层冗余白卡框（由父级左侧 L1 容器统一提供白表面），采用 `flex: 1 1 auto; display: flex; flex-direction: column; min-height: 0;` 以配合桌面端单滚动条布局。
  - 紧凑列表 `ul.queue-list`：取消单条悬浮卡片四周边框与圆角，改为全宽列表行 + 底部 `1px solid var(--pf-divider-subtle)`；垂直内边距 `0.55rem 0.75rem`。
  - 标题行：`-webkit-line-clamp: 2` 两行截断 + `overflow-wrap: anywhere`。
  - 元信息行：左侧等宽 8 位短 ID（`.pf-mono`）+ 条件展示 `item.updatedAt`（`v-if="item.updatedAt"`，用 `Intl.DateTimeFormat('zh-CN', { month: 'numeric', day: 'numeric', hour: '2-digit', minute: '2-digit' })` 格式化）；右侧语义状态徽标（`OPEN` → warning、`IN_REVIEW` → info、`CLOSED` → success）。
  - 零跳动交互：选中态 `background: var(--pf-selected-bg); box-shadow: inset 3px 0 0 var(--pf-selected-bar);`；选中悬停 `var(--pf-selected-bg-hover)`；未选中悬停 `var(--pf-bg-hover)`；`:focus-visible` 内嵌 `outline-offset: -2px`；Hover/Active/Selected-Hover 辅助文字使用 `var(--pf-text-secondary)`；所有按钮加 `scroll-margin-block: 1.5rem`。
  - 明确区分两种队列空态：无搜索无筛选时显示「暂无工单，可点击上方「+ 新建工单」创建。」；有搜索/筛选时显示「没有符合当前条件的工单。」+ 次级「查看全部工单」按钮。
  - 监听 `[items, () => props.selectedId, pending, error]`，在 `!pending && !error && props.selectedId` 时 emit `selected-visible`（`items.some(i => i.id === props.selectedId)`），其余情况 emit `null`。
  - 完整保留 `maxOffset = 1_000_000` 分页保护、`nextOffsetBlocked` 提示与 `focusSelection()`（在列聚焦选中项，离列回退 `#queue-title`）。

- [ ] **Step 2: 改造 `apps/frontend/src/cases/CaseAuditTimeline.vue`**
  - 保持现有 `watch` 加载逻辑，加载完成后 emit `count-change`（成功传 `entries.length`，错误或重置传 `null`）。
  - 样式更新为 `2px solid var(--pf-divider-strong)` 竖线 + CSS `::before` 实心圆点节点，等宽时间（`.pf-mono`），移除顶部分隔线（由外层 `<details class="audit-details">` 负责分区线）。

- [ ] **Step 3: 改造 `apps/frontend/src/cases/CaseEvidencePanel.vue`**
  - 完整保留所有文件校验、上传进度、预览/下载与 `unsupported`（404/405 降级提示）逻辑。
  - 上传区使用 `background: var(--pf-bg-subtle); border-radius: var(--pf-radius-sm); padding: var(--pf-space-3);`（无卡片阴影）；进度条设置 `accent-color: var(--pf-accent)`；提交按钮为中性次级样式不抢主操作焦点。
  - 附件列表每行在文件名下方同步展示 **8 位等宽短 ID**（`<code class="pf-mono" :aria-label="'证据编号 ' + entry.id">{{ entry.id.slice(0, 8) }}</code>`）· 文件体积 · 上传人；列表行以 `1px solid var(--pf-divider-subtle)` 分隔；展开的图片预览加 `1px solid var(--pf-divider-subtle)` 边框、微圆角与浅底。

- [ ] **Step 4: 改造 `apps/frontend/src/cases/CaseWorkspace.vue`**
  - **顶栏收敛**：移除巨大 `h2` 标题，将工作台标题设为语义清晰的 `.pf-sr-only`（有登录态时）或紧凑标题（`legacy` 联调凭据模式），避免三层松散堆叠。
  - **左侧单一 L1 工作区（`.workspace-sidebar.pf-surface`）**：
    - 顶部放置原生 `<details ref="createCasePanel" class="create-case-panel" @toggle="createOpen = $event.target.open">`（默认收起），`<summary>` 显示 `+ 新建工单`；创建成功时清空输入、将 `createCasePanel.value.open = false` 且 `createOpen.value = false`，再 `focusDetails()`；创建失败时保留输入内容与展开态。
    - 下方紧接 `1px solid var(--pf-divider-subtle)` 与 `<CaseQueue ... @selected-visible="selectedInQueue = $event" />`。
    - 严格落实唯一滚动策略：`@media (min-width: 58rem) and (min-height: 44rem)` 下 `.workspace-sidebar` 为 `position: sticky; top: 1rem; max-height: calc(100vh - 2rem); overflow: hidden;`；当 `.is-creating` 激活时，`.workspace-sidebar.is-creating` 转为 `overflow-y: auto;`，通过 `:deep(.queue-list)` 切为 `flex: none; overflow: visible;`，永不产生双层滚动条。低高度或窄屏取消 sticky。
  - **右侧单一 L1 详情工作区（`.detail.pf-surface`）按 6 段新顺序组织**：
    1. **Hero 焦点区**：顶部行展示工单详情标签 + 次级「返回队列」按钮；主标题 `<h4>`（默认溢出 3 行时折叠，通过 `ref="titleEl"` 检测 `scrollHeight > clientHeight + 1` 按需显示轻量「展开完整标题 / 收起」`aria-expanded` 按钮）；同区域展示唯一当前状态徽标（语义色 + 文字）与操作行——操作行**仅保留 1 个主按钮**（`OPEN` → `.pf-btn-primary`「开始审核」；`IN_REVIEW` → `.pf-btn-danger-primary`「关闭工单」+ 邻近低调终态提示「关闭后不可重新打开」），「刷新工单」为中性次级按钮。
    2. **辅助元信息带**：极简三步流转进度指示（`待审核 → 审核中 → 已关闭`，去除重复“当前状态” `<dl>` 行）+ 单行等宽完整工单 ID（可划选复制）与版本 `v{selected.version}`；当 `selectedInQueue === false` 时显示温和提示条：「该工单当前不在左侧筛选结果中。」
    3. **问题描述**（`v-if="selected.description"`）：`max-width: var(--pf-measure-prose)`（`42rem`）、行高 `1.65`、`white-space: pre-wrap; overflow-wrap: anywhere;`；默认限制 7 行，仅在 `descriptionEl` 实际溢出时显示「展开全文 / 收起」（`aria-expanded`）；通过 `watch(() => selected.value?.id)` 在切换工单时重置 `titleExpanded`、`descriptionExpanded` 与 `auditCount`，刷新同一工单时保持当前展开态。
    4. **调查与复核**（上提至描述与附件之间）：`<details :key="selected.id + '-investigation'" class="investigation-details" data-ai-state="unlinked">`，`<summary>` 含静态多色微光星点 +「调查与复核」+ 右侧低调「待接入」文字标；采用双层 `background-clip: padding-box, border-box` 实现 `1px` 静态柔和渐变细边，Hover/Focus 仅 `180ms` 克制静光过渡，绝不因展开循环动画；同步写入 `[data-ai-state="running"]:not([open])` 折叠态慢速流光边规则，展开态归于静态把动态焦点让给内部运行列表。
    5. **证据附件**：`<CaseEvidencePanel :key="selected.id" ... />`。
    6. **处理历史**（底部默认折叠）：`<details :key="selected.id + '-audit'" class="audit-details">`，`<summary>` 显示 `处理历史`（若有计数则附带 `({auditCount})`），内部挂载 `<CaseAuditTimeline ... @count-change="auditCount = $event" />`。
  - **未选工单空态**：右侧温和居中提示「从左侧队列选择一张工单查看详情，或展开左上角「+ 新建工单」创建。」。

- [ ] **Step 5: 验证 lint 与 build**
  Run: `npm --prefix apps/frontend run lint`、`npm --prefix apps/frontend run build`。
  Expected: 退出码 0，零错误。

- [ ] **Step 6: 提交阶段 3**
  ```bash
  git add apps/frontend/src/cases/CaseQueue.vue apps/frontend/src/cases/CaseAuditTimeline.vue apps/frontend/src/cases/CaseEvidencePanel.vue apps/frontend/src/cases/CaseWorkspace.vue
  git commit -m "style(frontend): redesign workspace layout, dense queue, progressive text, and case detail hierarchy"
  ```

---

### Task 4: 升级调查与复核面板并完成全量工程与业务场景验收

**Files:**
- Modify: `apps/frontend/src/runs/InvestigationRunsPanel.vue`
- Modify: `apps/frontend/src/review/InvestigationReviewPanel.vue`

**Interfaces:**
- Consumes: Task 1 的 `--pf-*` Token 与语义徽标类；既有 `investigationApi.js` 与 `reviewApi.js` 导出标签和 JSDoc 类型。
- Produces: 保持 `InvestigationRunsPanel` (`runs`, `loading`, `error`) 与 `InvestigationReviewPanel` (`report`, `review`, `loading`, `error`) 既有 props 签名完全兼容，零破坏性变更。

- [ ] **Step 1: 改造 `apps/frontend/src/runs/InvestigationRunsPanel.vue`**
  - 遵循 Spec Section 5.3 状态机判定优先级与后台刷新规则：
    - 首次加载（`runs === null && loading`）显示「正在加载调查运行…」；
    - 已有列表时再触发 `loading` 不清空列表，仅在标题旁显示轻量「更新中…」；
    - 首次失败（`runs === null && error`）显示 `role="alert"` 接口请求失败提示；已有列表刷新失败时保留列表并在上方叠加独立 `role="alert"`，与运行自身的 `runErrorLabels[run.errorCode]` 明确区分文案；
    - `runs === null`（默认占位）显示「调查运行接口待接入。」；`runs.length === 0` 显示「暂无调查记录。」；
    - 列表渲染：依据 OpenAPI `createdAt DESC, id DESC` 约定，`index === 0` 为最新运行；每条展示语义状态徽标（`QUEUED` neutral 静态点、`RUNNING` info、`SUCCEEDED` success、`FAILED` danger）+ 等宽时间（`.pf-mono`）+ `run.errorCode` 详细说明；遵循**单一动态焦点**，仅 `index === 0 && run.status === 'RUNNING'` 显示柔和呼吸状态点（`pf-ai-pulse`，`prefers-reduced-motion` 下静态）。

- [ ] **Step 2: 改造 `apps/frontend/src/review/InvestigationReviewPanel.vue`**
  - 三类信息清晰区分：
    - AI 调查结论与缺口置于 `background: var(--pf-ai-surface); border-left: 2px solid var(--pf-accent);` 轻标识区块内。
    - 人工复核结果独立成区：当 `review` 存在时，比对 `review.runId === report.runId && review.reportVersion === report.version`——两者均一致则展示对应语义徽标（`PENDING` → warning「待人工复核」、`APPROVED` → success「已通过」、`CHANGES_REQUESTED` → danger「需补充」）及可选 `reviewedBy` / `reviewedAt` / `note`；任一不一致则降级标示「历史报告复核记录（运行 #xxxx · 报告 v{review.reportVersion}）」。
  - **结论与引文关联**：每条 `claim` 限宽 `var(--pf-measure-prose)`，紧跟 `.citation-list` 渲染非交互紧凑等宽胶囊 `<span class="citation-chip pf-mono" :aria-label="'证据 ' + citation.evidenceId + ' 版本 ' + citation.version">{{ citation.evidenceId.slice(0, 8) }} · v{{ citation.version }}</span>`（本期纯展示，无假点击）。
  - **缺口与建议补证一对多配对**：在 `<script setup>` 用 `computed` 基于 `report.gaps` 与 `report.actions` 构建 `Map<gapId, Action[]>`，每个缺口下缩进渲染所有匹配的 `request_evidence` 补证建议（`└ 建议补证`），未匹配到任何 `gap.id` 的建议收集到 `unmatchedActions` 并在「其他建议补证」兜底分组展示。
  - 未接入/无报告占位文案清晰：「调查完成后可在这里查看报告并复核。」。

- [ ] **Step 3: 运行完整静态检查与构建验证**
  Run:
  ```powershell
  npm --prefix apps/frontend run lint
  npm --prefix apps/frontend run build
  git diff origin/main -- apps/frontend/package.json apps/frontend/package-lock.json contracts/ Makefile
  ```
  Expected: `lint` 退出码 0、`build` 退出码 0、受保护文件 diff 为空。

- [ ] **Step 4: 本地真实场景视觉与交互核验（对照 Spec Section 7.2 全部 9 组场景）**
  启动 Vite dev server 检查并逐项核对（不提交任何临时 mock 文件，验证后确保工作树干净）：
  1. 空队列、未选工单、搜索无结果三种空态区分；
  2. `1440×900` 建单收起首屏 ≥ 7 条工单，展开建单与矮窗口（`< 704px`）无双层滚动条；
  3. 极限长标题与 2000 字描述渐进折叠/展开、切单重置与刷新保持；
  4. `OPEN` 筛选下推进状态离列提示与「返回队列」焦点回退；建单失败保留内容与展开态；
  5. 附件短 ID 与图片预览；处理历史默认折叠与切单重置；
  6. AI 状态机各态、`gapId` 一对多配对、旧 `reportVersion` 降级提示与 `prefers-reduced-motion`；
  7. 全键盘导航、`960px`（`1920px` 200% 缩放）与 `720px`（`1440px` 200% 缩放）响应式无横向溢出。

- [ ] **Step 5: 提交阶段 4 并核对分支状态**
  ```bash
  git add apps/frontend/src/runs/InvestigationRunsPanel.vue apps/frontend/src/review/InvestigationReviewPanel.vue
  git commit -m "style(frontend): refine investigation runs and review panels with citations and gap pairing"
  git status --short --branch
  git log --oneline origin/main..HEAD
  ```
  Expected: 工作树干净，提交历史清晰，零未追踪临时文件。
