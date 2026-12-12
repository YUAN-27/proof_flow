# ProofFlow 前端设计系统规格书（暖纸档案风 · v3 最终版）

> **版本**：v3（最终定稿，收敛边界与交互细节，具备直接实施条件）
> **分支**：`feat/frontend-design-system`（独立 worktree：`.worktrees/frontend-design-system`，基于 `origin/main` `55f35e9`）
> **状态**：待最终审批（本轮仅修订设计规格书，暂不编写业务代码）

---

## 1. 设计目标与工程红线

ProofFlow 是面向客服售后争议调查与人工复核的专业工作台。本次设计建立**暖纸白 + 普鲁士深蓝**的现代档案工作台视觉系统，追求成熟、安静、精密、可信赖的长期使用体验（参考 Linear 的信息密度、GitHub 的操作可预测性与现代档案系统的阅读舒适度），并以**单点、具备明确业务语义的 AI 微光**建立产品辨识度。

### 工程红线（不可突破）
1. **零新增依赖**：`apps/frontend/package.json` 与 `package-lock.json` 零改动；不引入第三方 UI 组件库、CSS 框架、图标库或外网字体。
2. **不改后端契约与构建配置**：不修改 `contracts/`、`Makefile`、`Dockerfile`、`vite.config.js`、`eslint.config.js` 与任何 API 请求路径。
3. **零冗余抽象**：严格停留在现有 8 个 Vue SFC 边界内，不新增无实际使用价值的包装组件、全局状态管理或大片未使用的远期 CSS。
4. **可访问性与无障碍守恒**：所有正文与辅助文字在对应表面均满足 WCAG AA（≥ `4.5:1`），表单控件边框满足 WCAG 2.1 非文本对比度（≥ `3:1`），完整保留键盘焦点流转、ARIA 语义与 `prefers-reduced-motion` 降级。

---

## 2. v2 → v3 修订对照表

| 编号 | 修订领域 | v2 原方案问题 | v3 最终修订 | 修订理由 |
| --- | --- | --- | --- | --- |
| 1 | **焦点与队列同步** | 笼统宣称“返回队列精准回到原选中项”，忽略 `OPEN` 默认筛选导致推进后工单离列 | 明确双路径：在列则聚焦选中项，离列则回退至 `#queue-title`；不篡改用户筛选；保留右侧详情并在工单离列时温和提示 | 契合 `CaseQueue` 默认 `OPEN` 筛选与现有 `focusSelection()` 真实行为，避免错误预期 |
| 2 | **不可逆操作风险** | 「开始审核」与「关闭工单」共享同样式且未评估终态风险 | 本期（P0）以视觉与文案区分终态风险；原生 `<dialog>` 关闭二次确认规范定稿并归入 **P2 独立业务 PR**，不擅自改动现有直发流程 | `CLOSED` 不可逆，但改动提交流程超出本次设计系统范围，避免破坏既有验收流程 |
| 3 | **长文本防挤出核心区** | 详情标题与 2000 字描述无渐进折叠，极端文本会把操作与调查入口推至屏外 | 队列限 2 行；详情标题溢出 3 行时可展开/收起；描述溢出 7 行时可展开/收起；切换工单重置，刷新同工单保持阅读位置 | 兼顾 65535B 标题 / 2000 字描述契约与首屏一眼看到状态、主操作和调查入口 |
| 4 | **Sticky 与滚动边界** | 建单展开时侧栏滚动方案存在二义性；“首屏 7–9 条”表述过于刚性 | 唯一方案：常规桌面端（宽 ≥ 928px 且高 ≥ 704px）默认仅队列滚动；建单展开时侧栏整体滚动、取消内层滚动，**永不出现双层嵌套滚动条**；低高/窄屏取消 sticky；首屏“至少 7 条，通常 9 条以上” | 消除矮屏与展开建单时的裁切和双滚动条隐患 |
| 5 | **AI 状态机优先级** | 多条件并存（如已有记录时刷新失败）无判定顺序；外层与列表可能同时动效 | 定义 5 级严格互斥优先级；区分首次加载与后台刷新（刷新不清空列表防闪烁）；区分请求失败与运行 `FAILED` 文案；依据 OpenAPI `createdAt DESC, id DESC` 取最新运行；`review` 严格校对 `runId` + `reportVersion`；同一时刻仅 1 个主要动态焦点 | 消除状态冲突与视觉噪点，防止旧报告复核结果误标为当前结果 |
| 6 | **证据版本语义** | 误将 `evidenceSetVersion` 变化等同于单条引文过期；完整 ID 仅靠 `title` 悬停 | 严格区分 4 个 OpenAPI 版本字段；禁止仅因集合变化标红单条引文；附件列表同步显示 8 位短 ID；多条建议按 `gapId` 一对多配对；完整 ID 兼顾键盘/触屏可访问 | 保证司法/售后争议核查场景下的事实准确性 |
| 7 | **对比度与 CSS 规范** | `#6E6960` 在 Hover/Active/Selected-Hover 上低于 `4.5:1`；缺只读态、状态组合优先级与原生 `summary`/文件控件焦点规范 | `--pf-text-muted` 调整为 `#645F57`（全 8 种浅色表面 `4.63:1–6.33:1` 全部达标），Hover/Active/Selected-Hover 优先用 `#57534C`；补齐所有语义色实测对比度、合法 `var(--pf-*)` 语法、错误+焦点共存、只读 vs 禁用区分与状态优先级 | 彻底消除对比度缺陷与状态互相覆盖 bug |
| 8 | **细节体验与防过度设计** | 未区分 3 种空状态；未重置处理历史展开态；误用 `68ch` 估算中文字数；假定 200% 缩放必进单栏；提前写了远期样式 | 明确 3 种空状态文案；建单失败保留输入并保持展开；处理历史 `<details :key="selected.id + '-audit'">` 切单重置；中文正文阅读宽改为 `42rem`（约 44–46 汉字）；断点按实际 CSS viewport 适配（兼顾 960px 双栏与 720px 单栏）；严控不写僵尸 CSS | 落地干净克制，零冗余代码 |
| 9 | **实施分层与验收** | 未清晰拆分纯视觉改造与新增交互逻辑，缺边界验收用例 | 划分为 P0 / P1 / P2；单列「纯视觉改造」与「新增交互逻辑」清单；补齐 9 组高压验收场景 | 便于按步实施、精准评审与逐项回归 |

---

## 3. 视觉层级与桌面端布局规范

### 3.1 三层视觉架构（减少卡片堆叠）
- **L0 画布层**：暖纸白 `#F7F6F3`（`var(--pf-bg-canvas)`）。
- **L1 工作区表面层**：纯白 `#FFFFFF`（`var(--pf-bg-surface)`）+ 极轻纸面微影（`var(--pf-shadow-surface)`），全场仅用于 **左侧工作区**、**右侧详情工作区** 与 **居中登录卡片**。
- **L2 内部内容分区层**：**禁止卡片套卡片**。工作区内部的搜索区、工单列表、元信息、问题描述、证据附件、处理历史全部通过留白、标题字阶与 `1px solid var(--pf-divider-subtle)` 分隔线组织；同操作区域**仅保留 1 个视觉主按钮**。

### 3.2 Sticky 布局与滚动边界（唯一确定方案）
- **弹性画布**：主容器最大宽度 `86rem`（`1376px`），两侧留白在大屏下自适应舒展。
- **常规桌面端（`@media (min-width: 58rem) and (min-height: 44rem)`，即宽 ≥ `928px` 且高 ≥ `704px`）**：
  - 网格：`grid-template-columns: minmax(19.5rem, var(--pf-sidebar-width)) minmax(0, 1fr); align-items: start; gap: var(--pf-space-5);`
    - 宽屏（≥ `75rem / 1200px`）：`--pf-sidebar-width: 22.5rem`（`360px`）。
    - 中屏 / `1920px` 下 200% 缩放（`928px–1199px`）：`--pf-sidebar-width: 19.5rem`（`312px`），保证右栏详情仍有充足宽度且无横向滚动条。
  - 左侧工作区 `.workspace-sidebar`：`position: sticky; top: 1rem; max-height: calc(100vh - 2rem); display: flex; flex-direction: column; min-height: 0; min-width: 0; overflow: hidden;`
  - **建单面板收起态（默认）**：建单 `<summary>`、队列头部、筛选区、分页栏设为 `flex: 0 0 auto` 始终可见；**仅工单列表 `ul.queue-list` 为唯一滚动容器**（`flex: 1 1 auto; min-height: 0; overflow-y: auto;`）。在 `1440×900` 下首屏**至少可见 7 条工单（常规单行标题下通常 9～10 条）**。
  - **建单面板展开态（`.workspace-sidebar.is-creating`）**：由建单 `<details @toggle="createOpen = $event.target.open">` 切换类名——`.workspace-sidebar.is-creating` 转为 `overflow-y: auto;`，同时内部 `ul.queue-list` 切为 `flex: none; overflow: visible;`。**确保同一侧栏永远最多只有 1 条滚动条**，表单、提交按钮与分页永不被裁切。
- **低高度窗口（`max-height: 43.99rem`，即 `< 704px`）或窄屏（`max-width: 57.99rem`，即 `< 928px`）**：
  - 取消 `position: sticky`、`max-height` 与内部滚动，恢复自然整页文档流滚动。
  - 窄屏（`< 58rem`）折叠为单栏，详情标题设置 `scroll-margin-top: 1.5rem`，队列选中项与标题同样设置 `scroll-margin-block: 1.5rem`，确保键盘聚焦和 `focusDetails()` / `focusSelection()` 绝不被固定区域或视口边缘遮挡。
- **Flex / Grid 防撑破约束**：所有 Grid 轨道采用 `minmax(0, 1fr)`，所有可能包含长文本/长 ID/长文件名的 Flex/Grid 子项显式设置 `min-width: 0` 与 `overflow-wrap: anywhere`。

### 3.3 桌面端主工作台 ASCII 布局草图（`1440×900`）

```text
+======================================================================================+
|  ProofFlow  Investigator                        [当前客服 · staff_01]  [退出登录]     |
+======================================================================================+
|                                                                                      |
|  +- L1 左侧工作区 (sticky, 360px) ------+  +- L1 右侧详情工作区 (剩余宽度, min 0) ----+
|  | [+ 新建工单                      v]  |  | [1] 工单详情 Hero (最突出焦点)           |
|  |--------------------------------------|  | 序列号模糊导致的售后保修争议核查         |
|  | 工单队列                      [刷新] |  | (极端超长标题 >3 行时显示 [展开完整标题])|
|  | [搜索标题或工单 ID...       ] [搜索] |  | [审核中]  [■ 关闭工单]  [刷新] [返回队列] |
|  | 状态: [待审核                     v] |  |  *(终态说明: 关闭后不可重新打开)         |
|  |--------------------------------------|  |------------------------------------------|
|  | (唯一滚动区; 1440x900 至少 7 条,     |  | [2] 辅助元信息                           |
|  |  常规单行标题 9~10 条可见)           |  | 进度: ○ 待审核 — ● 审核中 — ○ 已关闭     |
|  |--------------------------------------|  | ID: cb9d71c5-81da-41c5-...  ·  版本 v2   |
|  | ┃ 序列号模糊导致的售后保修争议核查    |  | (若不在当前筛选列表: 温和提示离列)       |
|  | ┃ (最多两行截断...)                  |  |------------------------------------------|
|  | ┃ cb9d71c5  [审核中]                 |  | [3] 问题描述 (max-width: 42rem, 1.65行高)|
|  |--------------------------------------|  | 用户反馈外包装与机身序列号不一致，已上传   |
|  |   发票金额与订单实付存在 200 元差异   |  | 清晰开箱照片与购机发票...                |
|  |   a41f08b2  [待审核]                 |  | (超过 7 行时显示 [展开全文 / 收起])      |
|  |--------------------------------------|  |------------------------------------------|
|  |   物流签收异常但系统已自动确认收货    |  | [4] ✦ 调查与复核            [待接入  v]  |
|  |   9c22de10  [待审核]                 |  |  +-(静态微光细边; 本期 data-ai-state=  -+|
|  |--------------------------------------|  |  |  "unlinked", 展开后仅展示待接入文案) ||
|  |   ... (至少 7 条, 常规 9~10 条)      |  |  +--------------------------------------+|
|  |                                      |  |------------------------------------------|
|  |                                      |  | [5] 证据附件                      [刷新] |
|  |                                      |  | 上传区 (淡暖底): [选择文件] [上传附件]    |
|  |                                      |  | · invoice.pdf  e91a03b2 · 124KiB  [下载] |
|  |                                      |  | · photo.jpg    4f82c10a · 1.4MiB [预][下]|
|  |                                      |  |------------------------------------------|
|  | [< 上一页]     第 1 页     [下一页 >]|  | [6] ▸ 处理历史 (默认折叠, 切单自动重置)  |
|  +--------------------------------------+  +------------------------------------------+
|  ------------------------------------------------------------------------------------
|  ▸ 连接诊断
+======================================================================================+
```

---

## 4. Design Tokens 与可访问性完整规范（`src/styles/tokens.css`）

### 4.1 色彩 Token 与实测 WCAG 对比度

#### 表面与文字（全浅色表面均满足 WCAG AA ≥ `4.5:1`）

| Token | 色值 | `#FFFFFF` | `#F7F6F3` | `#F1EFEA` | `#EAE6DE` (Hover) | `#E1DCD2` (Active) | `#EBF0F6` (Selected) | `#E1E9F3` (Sel-Hover) | 用途 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| `--pf-text-primary` | `#1C1B19` | `17.21:1` | `15.92:1` | `14.98:1` | `13.83:1` | `12.60:1` | `15.02:1` | `14.06:1` | 主标题、正文、输入文字 |
| `--pf-text-secondary` | `#57534C` | `7.64:1` | `7.07:1` | `6.65:1` | `6.14:1` | `5.60:1` | `6.67:1` | `6.24:1` | 次级标签；Hover / Active / Selected-Hover 辅助文字 |
| `--pf-text-muted` | `#645F57` | `6.33:1` | `5.86:1` | `5.51:1` | `5.09:1` | `4.63:1` | `5.53:1` | `5.17:1` | 统一辅助文字（全 8 种浅色表面均 ≥ `4.63:1`） |

#### 边框、状态与语义色（全部实测校验）

| 类别 | Token | 色值 | 实测对比度与说明 |
| --- | --- | --- | --- |
| **背景表面** | `--pf-bg-canvas` / `--pf-bg-surface` / `--pf-bg-subtle` | `#F7F6F3` / `#FFFFFF` / `#F1EFEA` | L0 画布 / L1 工作区 / 次级浅底 |
| | `--pf-bg-hover` / `--pf-bg-active` / `--pf-ai-surface` | `#EAE6DE` / `#E1DCD2` / `#FAF9F6` | 暖灰悬停 / 按下 / AI 区块极淡底 |
| **装饰分隔线** | `--pf-divider-subtle` / `--pf-divider-strong` | `#E8E5DE` / `#D9D5CC` | 仅用于内部分区线、列表行分隔、时间轴竖线 |
| **交互控件边框** | `--pf-control-border` / `--pf-control-border-hover` | `#888276` / `#6B655B` | 白底 **`3.82:1`** / **`5.77:1`**（满足 WCAG 非文本 ≥ `3:1`） |
| | `--pf-control-border-focus` / `--pf-control-border-error` | `#1E3A5F` / `#9B2C22` | 白底 **`11.50:1`** / **`7.56:1`** |
| **主操作与选中** | `--pf-accent` / `--pf-accent-hover` / `--pf-accent-active` | `#1E3A5F` / `#152B47` / `#0F2036` | 白字对比度 **`11.50:1`** / **`14.30:1`** / **`16.40:1`** |
| | `--pf-selected-bg` / `--pf-selected-bg-hover` / `--pf-selected-bar` | `#EBF0F6` / `#E1E9F3` / `#1E3A5F` | 队列选中浅蓝底 / 选中悬停 / 内嵌 `3px` 指示条 |
| | `--pf-focus-ring` | `rgba(30, 58, 95, 0.28)` | 输入框焦点辅助光晕 |
| **禁用与只读** | `--pf-disabled-bg` / `--pf-disabled-text` / `--pf-disabled-border` | `#F3F1EC` / `#8C867B` / `#D5D1C8` | 禁用态（不可交互，文字 `3.20:1` 弱化但可辨） |
| | `--pf-readonly-bg` / `--pf-readonly-border` | `#F1EFEA` / `#D9D5CC` | 只读态（保留 `--pf-text-primary` 高可读可复制） |
| **语义状态色** | `--pf-warning-bg` / `--pf-warning-text` / `--pf-warning-border` | `#FBF3E4` / `#7A4B11` / `#E5C996` | 文字对比度 **`6.70:1`**（待审核 / 待人工复核） |
| | `--pf-info-bg` / `--pf-info-text` / `--pf-info-border` | `#EBF0F6` / `#1E3A5F` / `#BACCE0` | 文字对比度 **`10.04:1`**（审核中 / 调查中） |
| | `--pf-success-bg` / `--pf-success-text` / `--pf-success-border` | `#EBF3EE` / `#1F5138` / `#BDD9C4` | 文字对比度 **`8.11:1`**（已关闭 / 调查完成 / 已通过） |
| | `--pf-danger-bg` / `--pf-danger-text` / `--pf-danger-border` | `#FBECEB` / `#8C2D23` / `#E4B8B4` | 文字对比度 **`7.28:1`**（调查失败 / 需补充 / 错误告警） |
| **终态危险操作** | `--pf-danger-action` / `--pf-danger-action-hover` | `#8C2D23` / `#6F221A` | 仅用于不可逆「关闭工单」主操作（白字 **`7.88:1`**） |
| **AI 微光色** | `--pf-ai-prism-1` .. `--pf-ai-prism-4` | `#1E3A5F` / `#2B6D7D` / `#B58138` / `#5C4E8A` | 普鲁士蓝 → 雾青 → 暖金 → 靛紫（仅用于调查入口与 `running` 点） |

### 4.2 排版、尺寸与动效 Token（合法 CSS Custom Properties）

```css
:root {
  --pf-font-display: "Iowan Old Style", "New York", "Sitka Heading", "Sitka Display",
    Georgia, "Songti SC", "STSong", serif;
  --pf-font-sans: -apple-system, BlinkMacSystemFont, "Segoe UI", "PingFang SC",
    "Hiragino Sans GB", "Microsoft YaHei", "Noto Sans CJK SC", sans-serif;
  --pf-font-mono: ui-monospace, "Cascadia Mono", "SFMono-Regular", Menlo,
    Consolas, "Liberation Mono", monospace;

  /* 中文正文 14.5px，辅助信息硬下限 13px */
  --pf-text-xs: 0.8125rem;    /* 13px */
  --pf-text-sm: 0.875rem;     /* 14px */
  --pf-text-base: 0.90625rem; /* 14.5px */
  --pf-text-md: 1rem;         /* 16px */
  --pf-text-lg: 1.125rem;     /* 18px */
  --pf-text-xl: 1.375rem;     /* 22px */

  --pf-leading-tight: 1.35;
  --pf-leading-normal: 1.55;
  --pf-leading-prose: 1.65;

  /* 中文正文阅读宽度：42rem (672px)，14.5px 下约 44~46 个汉字/行（避免 68ch 跨字体波动） */
  --pf-measure-prose: 42rem;

  --pf-space-1: 0.25rem;
  --pf-space-2: 0.5rem;
  --pf-space-3: 0.75rem;
  --pf-space-4: 1rem;
  --pf-space-5: 1.25rem;
  --pf-space-6: 1.5rem;
  --pf-space-8: 2rem;

  --pf-radius-xs: 0.25rem;
  --pf-radius-sm: 0.375rem;
  --pf-radius-md: 0.625rem;
  --pf-radius-pill: 999px;

  --pf-shadow-surface: 0 1px 2px rgba(28, 27, 25, 0.04), 0 0 0 1px var(--pf-divider-subtle);
  --pf-shadow-elevated: 0 6px 20px rgba(28, 27, 25, 0.06), 0 0 0 1px var(--pf-divider-subtle);

  --pf-ease: cubic-bezier(0.2, 0, 0, 1);
  --pf-duration-fast: 140ms;
  --pf-duration-normal: 180ms;
  --pf-duration-ai: 8s;

  --pf-container-max: 86rem;  /* 1376px */
  --pf-sidebar-width: 22.5rem;/* 360px */
}
```

### 4.3 状态组合优先级与原生控件焦点规范

1. **状态优先级（从高到低，CSS 中通过 `:not(:disabled)` 强制约束）**：
   `Disabled` > `Readonly` > `Selected` > `Error + Focus` > `Focus-visible` > `Active` > `Hover` > `Default`。
   - **Disabled 不可被覆盖**：所有 `:hover`、`:active` 均写成 `:not(:disabled):hover`，禁用按钮/列表项绝不触发悬停变色。
   - **Selected 不被暖灰 Hover 覆盖**：队列选中项悬停使用专属 `var(--pf-selected-bg-hover)`，保持蓝色系语义连续且保留左侧 `3px` 内嵌指示条（`box-shadow: inset 3px 0 0 var(--pf-selected-bar)`）。
   - **Error 与 Focus 共存**：`[aria-invalid="true"]:focus-visible` 保留 `border-color: var(--pf-control-border-error)` 同时渲染 `outline: 2px solid var(--pf-control-border-focus); outline-offset: 2px;`，错误状态与键盘焦点同时清晰可见。
2. **原生控件焦点规范**：
   - `button:focus-visible` / `summary:focus-visible`：`outline: 2px solid var(--pf-control-border-focus); outline-offset: 2px; border-radius: var(--pf-radius-sm);`。
   - `input:not([type="file"]):focus-visible`、`textarea:focus-visible`、`select:focus-visible`：`border-color: var(--pf-control-border-focus); box-shadow: 0 0 0 3px var(--pf-focus-ring); outline: 2px solid transparent;`（兼顾 Windows 高对比度模式）。
   - `input[type="file"]`：豁免全局文本框边框；为 `::file-selector-button` 提供统一次级按钮边界（`border: 1px solid var(--pf-control-border)`），并为 `input[type="file"]:focus-visible` 设置清晰外焦点环。
   - 队列列表项 `li button:focus-visible`：`outline: 2px solid var(--pf-control-border-focus); outline-offset: -2px;`（内嵌焦点环，零布局跳动）。
3. **只读态 vs 禁用态**：
   - `:disabled` 使用 `var(--pf-disabled-bg)`、`var(--pf-disabled-text)`、`var(--pf-disabled-border)` 与 `cursor: not-allowed`。
   - `[readonly]` 使用 `var(--pf-readonly-bg)`、`var(--pf-text-primary)`、`1px dashed var(--pf-readonly-border)` 与 `cursor: text`，保持高可读性与划选复制能力。

---

## 5. 关键交互状态转换表与异常场景规则

### 5.1 工单状态推进、建单与队列焦点转换表

| 触发场景 | 右侧详情行为 | 左侧队列行为（筛选/分页） | 焦点与提示规则 |
| --- | --- | --- | --- |
| **点击队列项选中工单** | 加载并展示目标工单详情；重置标题/描述展开状态；重置处理历史为折叠 | 保持当前筛选、搜索、分页不变；高亮 `[aria-current]` | 调用 `focusDetails()` 聚焦 `#case-detail-title` |
| **点击「返回队列」** | 保持当前详情可见 | 保持当前筛选、搜索、分页不变 | 调用 `focusSelection()`：原工单仍在当前列表 → 聚焦对应 `button[aria-current]`；已不在当前列表 → 回退聚焦 `#queue-title` |
| **推进状态（`OPEN → IN_REVIEW`）** | 保留右侧当前工单详情（显示新状态与新版本）；保持标题/描述展开状态 | **不自动修改用户筛选**（若队列筛选 `OPEN`，队列刷新后该工单自然移出列表） | 顶部通知「状态已更新。」；当队列刷新后确认 `selected.id` 不在当前队列列表中时，在详情元信息下方显示温和提示：「该工单当前不在左侧筛选结果中。」 |
| **关闭工单（`IN_REVIEW → CLOSED`）** | 本期沿用现有推进请求，视觉上以 `.pf-btn-danger-primary` 与一行终态说明（「关闭后不可重新打开」）提示风险；成功后保留详情 | 不自动修改用户筛选 | 同上（**P2 独立业务 PR** 补齐原生 `<dialog>` 二次确认：展示标题+短 ID、默认聚焦「取消」、提交期双禁用、`409` 自动关闭并提示刷新） |
| **推进遇 `409 VERSION_CONFLICT`** | `requiresRefresh = true`，禁用推进按钮，保留「刷新工单」可用 | 不变更 | 显示 `role="alert"` 冲突提示；点击「刷新工单」后保持当前展开态与阅读位置 |
| **建单成功** | 展示新工单详情；重置展开态 | 触发队列刷新，**不重置用户筛选/搜索/分页** | 清空表单、自动收起建单 `<details>`、调用 `focusDetails()`；若新工单不符合当前筛选/分页，详情照常展示并提示「该工单当前不在左侧筛选结果中。」 |
| **建单失败（400/401/网络错）** | 保留原选中详情不变 | 不变更 | **保留用户已填写的标题与描述，保持建单 `<details>` 展开**，显示 `role="alert"` 错误提示 |
| **三种空状态** | 未选工单：居中温和提示“从左侧队列选择一张工单查看详情，或展开左上角新建工单。” | 无筛选无数据：“暂无工单，可点击上方「+ 新建工单」创建。”<br>有搜索/筛选无数据：“没有符合当前条件的工单。” +「查看全部工单」次级按钮 | 三者文案明确区分，避免混淆 |

### 5.2 极端长文本渐进展开规则（不截断原始数据）
- **队列标题**：CSS `-webkit-line-clamp: 2`，始终最多 2 行。
- **详情标题**：默认 CSS 限制 3 行；仅在挂载/数据变更后实测 `scrollHeight > clientHeight + 1` 时渲染轻量「展开完整标题 / 收起」按钮（`aria-expanded`），正常短标题零多余控件。
- **问题描述**：`max-width: var(--pf-measure-prose)`（`42rem`），默认 CSS 限制 7 行；仅在实际溢出时渲染「展开全文 / 收起」按钮（`aria-expanded`），展开后可完整阅读、划选与复制。
- **重置边界**：切换工单（`selected.id` 改变）重置 `titleExpanded = false`、`descriptionExpanded = false`；刷新同一工单（`selected.id` 不变）保留展开状态。

### 5.3 AI 微光状态机与判定优先级（严格互斥）

依据 OpenAPI `listInvestigationRuns` 契约，服务端按 **`createdAt DESC, id DESC`** 返回分页，因此当 `runs.length > 0` 时，**`latestRun = runs[0]`** 为最新运行。

| 优先级 | 判定条件 | `data-ai-state` | 视觉与动效表现 | 文案与异常区分 |
| --- | --- | --- | --- | --- |
| **1** | `runs === null && loading` | `loading` | 静态暖灰细边，无动画 | 「正在加载调查运行…」（首次加载） |
| **2** | `runs === null && Boolean(error)` | `error` | 静态砖红边，无动画 | `role="alert"` 接口请求失败提示（与运行 `FAILED` 严格区分） |
| **3** | `runs === null`（**本期默认**） | `unlinked` | 静态柔和微光细边 + 静态星点，无动画 | 摘要标「待接入」，展开后展示「调查运行接口待接入。」/「调查完成后可在这里查看报告并复核。」——**严禁呈现看似真实的结论** |
| **4** | `runs.length === 0` | `empty` | 静态暖灰细边，无动画 | 「暂无调查记录。」（若叠加刷新错误，保留空态并独立显示 `role="alert"`） |
| **5a** | `latestRun.status === 'QUEUED'` | `queued` | 静态细边 + 静态暖灰圆点，无动画 | 「等待运行」 |
| **5b** | `latestRun.status === 'RUNNING'` | `running` | **唯一允许持续动画的状态**；遵循**单一动态焦点**：<br>• 折叠态：外层缓慢流光边（`8s`）+ 静态点<br>• 展开态：外层恢复静态微光边，仅最新运行条目展示呼吸状态点（`2.4s`） | 「调查中」 |
| **5c** | `latestRun.status === 'SUCCEEDED'` | `succeeded` | 停止动画，静态微光/暖灰细边 + 松绿标 | 「调查完成」 |
| **5d** | `latestRun.status === 'FAILED'` | `failed` | 停止动画，砖红边 + 砖红标 | 「调查运行失败」+ `runErrorLabels[errorCode]`（与请求失败文案严格区分） |

- **后台刷新防闪烁**：当 `Array.isArray(runs) && runs.length > 0` 且再次触发 `loading` / `error` 时，**维持优先级 5 的已有列表与状态不变**，仅在标题旁提示「更新中…」或顶部叠加独立刷新失败 `role="alert"`，绝不整块闪烁或退回 `unlinked`。
- **人工复核独立展示与版本绑定**：
  - 仅当 `review.runId === latestRun.id && review.reportVersion === report?.version` 时，将 `review` 展示为当前报告的复核状态（`PENDING` 使用独立暖琥珀「待人工复核」待办徽标，与运行状态分离）。
  - 若 `review` 指向旧 `runId` 或旧 `reportVersion`，须明确降级标注为「历史报告复核记录（报告 v{review.reportVersion}）」，避免被误认为当前调查结论的复核结果。
- **`prefers-reduced-motion: reduce`**：关闭全部动画（含 `running` 态），保留清晰静态渐变描边与文字状态徽标。Hover 与 `:focus-visible` 仅提供 `180ms` 短暂克制的静态光泽微调，不触发循环动画。

### 5.4 证据版本语义与可核验性规范

| 契约字段 | 所属对象 | 精确业务含义 | 前端展示与核验规则 |
| --- | --- | --- | --- |
| `evidenceSetVersion` | `InvestigationRun` | 调查运行时锁定的整套证据集合快照版本 | 未来接入后：若集合版本变化，仅在报告区提示「本次调查后，工单证据集合已发生变化」，**严禁直接断定某条具体引文过期** |
| `citation.version` | `EvidenceCitation` | 该条引文实际引用的具体证据版本 | 引文渲染为非交互紧凑胶囊 `[短ID(8位) · v{version}]`；仅当未来确认**同一 `evidenceId` 存在更新版本号**时才标记该引文过期 |
| `report.version` | `InvestigationReport` | 调查报告自身版本号 | 与 `review.reportVersion` 比对以校验复核归属 |
| `review.reportVersion` | `InvestigationReview` | 人工复核所针对的报告版本 | 不等于当前 `report.version` 时标为历史复核记录 |

- **短 ID 双向核对与无障碍访问**：
  - `CaseEvidencePanel.vue` 附件列表每行同步展示等宽 8 位短 ID（`entry.id.slice(0, 8)`），与引文胶囊一一对应，便于客服肉眼核对；同时通过 `aria-label` 或可读完整文本保障屏幕阅读器与键盘/触屏用户能获取完整信息（工单详情 ID 直接完整展示且可选择复制；完整证据 ID 展开/复制交互归入 P2，本期不增加未实现的假按钮）。
- **缺口与补证建议一对多配对**：`InvestigationReviewPanel.vue` 按 `action.gapId` 建立一对多分组（`Map<gapId, Action[]>`），同一缺口关联多条补证建议时全部缩进展示在其下方；未匹配到 `gap.id` 的建议归入「其他建议补证」兜底分组。

---

## 6. 实施范围分层（P0 / P1 / P2）与改动拆分

### 6.1 P0 / P1 / P2 优先级划分

- **P0（本期必须实施，核心交付）**
  1. 新建 `src/styles/tokens.css` 与 `src/styles/base.css`（全量实测对比度达标 Token、合法 `var(--pf-*)`、全 7 种交互与只读/禁用态、原生控件焦点规范），在 `src/main.js` 引入。
  2. 全面迁移 8 个现有 Vue SFC 至三层暖纸档案架构，消除卡片套卡片，收敛顶栏与居中登录卡。
  3. 左侧工作区单卡化：顶部原生 `<details>` 折叠建单（创建成功收起、失败保留内容与展开态）+ 高密度两行截断队列 + 零跳动选中/悬停 + 唯一确定的 sticky/单滚动条布局策略。
  4. 右侧详情按 6 段新顺序重组：突出标题/状态/唯一主操作（以视觉与终态文案区分「关闭工单」风险）、去重状态展示、长标题(>3行)/长描述(>7行)渐进展开与切单重置、上提「调查与复核」、默认折叠且切单重置的「处理历史」。
  5. 落实 `data-ai-state="unlinked"` 静态微光占位与 `InvestigationRunsPanel` / `InvestigationReviewPanel` 现有 props 对应的真实样式（含三类信息区分、引文胶囊、一对多 `gapId` 缺口配对、状态机基础样式、`prefers-reduced-motion`），**不编写大量暂时无法触发的冗余远期 CSS**。
  6. 明确 3 种空状态文案；处理工单推进/建单后不在当前筛选列表时的温和提示与既有 `focusDetails()` / `focusSelection()` 兼容；附件列表同步显示 8 位短 ID。
- **P1（本期低成本顺带优化，零业务风险）**
  1. 「处理历史」折叠摘要在已加载时轻量展示记录数（如 `处理历史 (3)`）。
  2. 队列项条件兼容 `item.updatedAt`（仅在未来 API 返回该字段时渲染，当前无字段不占位）。
- **P2（独立后续任务 / 待 PR #40–#44 合入后实施）**
  1. 独立业务 PR：不可逆「关闭工单」原生 `<dialog>` 二次确认（展示标题+短 ID、默认聚焦「取消」、提交期双禁用、`409` 自动关闭并提示刷新）。
  2. 调查与复核真实 API 接入：按第 5.3 节 5 级优先级计算 `data-ai-state` 与 `data-review-pending`，启用后台刷新防闪烁与 `review.runId` / `reportVersion` 校验。
  3. 证据联动核验：引文点击定位附件、完整证据 ID 键盘/触屏可展开复制、集合变化提示与同 `evidenceId` 过期引文标记。
  4. 首轮暂存的高光备选与深色主题变量覆写。

### 6.2 纯视觉改造 vs 新增交互逻辑（严格分离说明）

| 类别 | 具体改动项 | 涉及文件 |
| --- | --- | --- |
| **纯视觉改造（零行为变更）** | 建立 `tokens.css` / `base.css`；统一三层暖纸白 + 普鲁士蓝配色、字阶（正文 `14.5px` / 辅助 ≥ `13px`）、`#888276` 控件边框、42rem 中文阅读宽、状态徽标、紧凑队列分隔列表、零跳动内嵌选中条、AI 静态微光描边、三类信息分区、终态按钮视觉区分、sticky 与多端响应式 CSS | `src/styles/tokens.css`（新增）、`src/styles/base.css`（新增）、`src/main.js`、全部 8 个 Vue SFC 的 `<style>` 与语义类名 |
| **新增轻量交互逻辑（受控、零外部依赖）** | 1. 建单 `<details>` 展开状态同步（`@toggle` 切换侧栏 `.is-creating` 防止双滚动条，成功提交自动 `open = false`，失败保持展开）<br>2. 详情极端长标题（>3 行）与长描述（>7 行）溢出检测及「展开 / 收起」按钮（切换工单重置，刷新同工单保持）<br>3. 详情信息重排 + 处理历史 `<details :key="selected.id + '-audit'">` 默认折叠与切单重置<br>4. 队列当前可见性同步（`CaseQueue` emit 选中工单是否在当前筛选列表中，供 `CaseWorkspace` 显示温和离列提示，不修改 `focusSelection()` 回退逻辑）<br>5. `InvestigationReviewPanel` 按 `gapId` 将 `actions` 与 `gaps` 一对多分组渲染；`CaseEvidencePanel` 展示 8 位短 ID | `CaseWorkspace.vue`、`CaseQueue.vue`、`CaseAuditTimeline.vue`、`CaseEvidencePanel.vue`、`InvestigationReviewPanel.vue` |

### 6.3 涉及文件清单与实施顺序

严格按以下 4 个阶段顺序实施（共 2 个新增样式文件 + 1 个入口文件 + 8 个现有 Vue 组件，零新增组件与依赖）：

1. **阶段 1 — 样式底座**：新增 `apps/frontend/src/styles/tokens.css`、`apps/frontend/src/styles/base.css`，更新 `apps/frontend/src/main.js`。
2. **阶段 2 — 外壳与登录**：改造 `apps/frontend/src/App.vue`、`apps/frontend/src/cases/StaffWorkspace.vue`。
3. **阶段 3 — 工作台主流程**：改造 `apps/frontend/src/cases/CaseWorkspace.vue`、`apps/frontend/src/cases/CaseQueue.vue`、`apps/frontend/src/cases/CaseEvidencePanel.vue`、`apps/frontend/src/cases/CaseAuditTimeline.vue`。
4. **阶段 4 — 调查与复核面板 + 验证**：改造 `apps/frontend/src/runs/InvestigationRunsPanel.vue`、`apps/frontend/src/review/InvestigationReviewPanel.vue`；执行 `npm run lint`、`npm run build`、零依赖 diff 检查及第 7 节全量场景验收。

---

## 7. 验收标准（工程基线 + 9 组真实业务场景）

### 7.1 自动化与工程基线
- `npm --prefix apps/frontend run lint` 退出码 0、零错误。
- `npm --prefix apps/frontend run build` 退出码 0、零错误。
- `git diff origin/main -- apps/frontend/package.json apps/frontend/package-lock.json contracts/ Makefile` 为空。
- 不向 `apps/frontend/src/` 提交常驻 mock/preview 代码。

### 7.2 真实业务视觉与交互验收矩阵
1. **默认 `OPEN` 筛选下推进状态并返回队列**：选中 `OPEN` 工单 → 点击「开始审核」推进至 `IN_REVIEW` → 右侧详情保留且提示该工单已不在当前筛选结果中 → 点击「返回队列」焦点准确回退至 `#queue-title`，不篡改用户筛选条件。
2. **搜索或分页后新建不符合筛选条件的工单**：在 `IN_REVIEW` 筛选或带搜索词/第 2 页时展开建单并创建 → 建单面板自动收起、焦点移至右侧新工单详情、显示温和离列提示；模拟建单失败时，已填内容保留且面板保持展开。
3. **极限长度标题与 2000 字描述同时出现**：队列仅显示 2 行并省略；详情标题默认收敛至 3 行并出现「展开完整标题」，描述收敛至 7 行并出现「展开全文」，状态、主操作与「调查与复核」入口首屏可见；切换工单后展开状态重置，刷新同一工单保持展开。
4. **低高度窗口展开建单面板**：在 `1366×768` / 视口高 `< 704px` 与 `1440×900` 展开建单表单，验证侧栏绝不出现双层嵌套滚动条，表单提交按钮与分页栏不被裁切；常规 `1440×900` 建单收起时首屏至少可见 7 条工单（单行标题 9～10 条）。
5. **空队列、未选择工单、搜索无结果**：三种空状态文案与操作按钮清晰区分，无塌陷或视觉歧义。
6. **已有调查记录时刷新失败 & 最新运行与历史复核并存**（本地临时 props 核对，不入库）：验证刷新失败不清空已有运行列表、请求失败与运行 `FAILED` 文案区分、旧 `reportVersion` 复核记录被降级标为历史记录、`running` 态遵守单一动态焦点原则。
7. **AI 状态全覆盖**（本地临时 props 核对）：验证 `unlinked`（静态微光、无假结论）、`empty`、`loading`、`error`、`queued`、`running`、`succeeded`、`failed` 与独立 `PENDING` 复核提示全部符合状态机规范。
8. **多版本证据引用与附件核对**：验证附件列表显示 8 位短 ID 与引文胶囊对应；多条补证建议关联同一 `gapId` 全部展示，未匹配建议落入兜底分组；不因 `evidenceSetVersion` 误标单条引文过期；多附件 + 大图预览展开布局稳定。
9. **全键盘操作、窄屏、200% 缩放与 `prefers-reduced-motion`**：纯键盘完成登录 → 建单 → 审单 → 展开/收起长文本与历史 → 返回队列；验证 `1920px` 200% 缩放（`960px` 双栏）与 `1440px` 200% 缩放（`720px` 单栏）以及移动端均无横向溢出；开启 `prefers-reduced-motion` 后零动画运行。
