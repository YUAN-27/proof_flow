# 客服账号运维与会话撤销（PF-002）

## 目标

让运维可以开通、禁用、启用、重置密码并主动撤销客服会话，并保证这些操作对**已建立**的会话立即生效。当前实现只按登录时刻的 `staff_accounts.enabled` 拒绝新登录，已登录会话在退出、闲置超时或进程重启前一直有效，也没有主动撤销入口。

## 现状

- 账号是 `infra/mysql/migrations/V003__staff_accounts.sql` 中的一行：`username`、`password_hash`、`tenant_id`、`actor_id`、`enabled`，由管理员手工写入 SQL。
- 登录走 Spring Security 表单登录，会话保存在 Java 进程内存，闲置 30 分钟失效。
- `StaffSecurityConfiguration.staffUserDetailsService` 每次登录查一次库；之后的请求只用会话里的 `StaffAccount`，不再查库。
- 没有任何管理接口、CLI 或撤销机制。

## 决策

1. **管理入口用 HTTP API，不用 SQL 或 CLI。** 运维已能访问 HTTPS 站点，HTTP 便于用 `curl` 复现和回归，也能被 CI 的 HTTP 测试覆盖。CLI 需要 `docker compose exec` 和额外启动上下文，验证成本更高。
2. **管理接口用独立静态凭据 `PROOFFLOW_STAFF_ADMIN_TOKEN`。** 不引入角色体系，也不复用客服会话或旧的 Bearer token；令牌未配置时管理接口一律 `401`（失败即关闭），避免误暴露。
3. **会话撤销用数据库里的 `session_epoch`，不用内存 SessionRegistry。** 登录时把账号当前 `session_epoch` 写进会话；之后每个已认证请求重新读库，比对账号是否存在、`enabled` 是否为真、`session_epoch` 是否与登录时一致。任一不符就使会话失效并返回 `401`。
   - 优点：禁用、重置密码、主动撤销共用一套判定；多实例部署天然一致；Java 进程重启后不会出现"复活"。
   - 代价：每个已认证请求多一次主键查询。当前单实例、流量低，先接受；需要时再加短 TTL 缓存。
   - 禁用与重置密码、撤销一样会自增 `session_epoch`，因此"禁用→重新启用"不会让停用期间的旧会话复活。
4. **密码规则**：12–72 个 UTF-8 字节。BCrypt 只使用前 72 字节，超出部分会被静默截断，所以这里显式拒绝。
5. **SQL 迁移 V004** 只加一列，不改既有约束；已部署环境需手工执行一次。

## 接口

前缀 `/api/v1/admin/staff`，全部要求 `Authorization: Bearer <PROOFFLOW_STAFF_ADMIN_TOKEN>`，无 cookie、无 CSRF。仅在 `proofflow.staff.enabled=true` 时注册。

| 方法 | 路径 | 说明 | 成功 |
| --- | --- | --- | --- |
| `POST` | `/api/v1/admin/staff` | 开通账号，字段 `username`、`password`、`tenantId`、`actorId` | `201` + `Location` |
| `GET` | `/api/v1/admin/staff` | 列出账号（不含密码哈希） | `200` |
| `PATCH` | `/api/v1/admin/staff/{username}` | `{"enabled": false}` 禁用或 `true` 启用 | `200` |
| `POST` | `/api/v1/admin/staff/{username}/password` | `{"password": "..."}` 重置密码并撤销会话 | `204` |
| `POST` | `/api/v1/admin/staff/{username}/sessions/revoke` | 撤销该账号全部会话 | `204` |

错误：令牌缺失或错误 `401`；字段非法或密码不合规 `400`；账号不存在 `404`；用户名重复 `409`；数据库不可用 `503`。

用户名规则沿用数据库约束 `^[a-z0-9][a-z0-9._-]{0,63}$`；`tenantId`、`actorId` 去空白后非空且不超过 191 字符；`(tenantId, actorId)` 唯一冲突按 `409` 处理。

## 会话判定

新增 `StaffSessionRevalidationFilter`，挂在客服安全链上，位于 `AuthorizationFilter` 之前，只处理已认证的 `StaffAccount` 请求（`/api/v1/cases/**` 与 `/api/v1/staff/me`）：

1. 按 `username` 查账号。
2. 账号不存在、`enabled=false` 或 `session_epoch` 与登录时不同 → `session.invalidate()`、清空 `SecurityContext`、返回 `401`。
3. 否则放行。

未认证请求不受影响，仍由 `authorizeHttpRequests` 返回 `401`。

## 改动清单

- `infra/mysql/migrations/V004__staff_session_epoch.sql`：`staff_accounts` 增加 `session_epoch INT NOT NULL DEFAULT 0`。
- `StaffAccountRepository` + `MySqlStaffAccountRepository`：账号读写，含 `verifyReady()` 启动自检。
- `StaffAccountAdminController`、`StaffAdminSecurityConfiguration`（含令牌过滤器）。
- `StaffAccount` 增加 `sessionEpoch`；`StaffSecurityConfiguration` 改为经仓库取账号并接入校验过滤器；`MySqlCaseConfiguration` 提供仓库 bean。
- 测试：`StaffAccountAdminControllerTest`、`StaffSessionRevalidationTest`、`MySqlStaffAccountRepositoryTest`（需 MySQL，按环境变量启用），并调整 `StaffSessionTest`、`StaffAccountLookupTest`。
- 文档：`docs/case-api.md` 增加运维章节；`.env.example`、`compose.evidence.yaml` 透传 `PROOFFLOW_STAFF_ENABLED` 与 `PROOFFLOW_STAFF_ADMIN_TOKEN`。

## 验证

1. `mvn test`：管理接口鉴权与校验、禁用/重置/撤销后既有会话 `401`、重新登录行为。
2. 临时 MySQL（挂载 `infra/mysql/migrations`）+ 本机启动 Java，走真实 HTTP：开通两位客服 → 分别登录 → 禁用 A（A 的 `/me` 立即 `401`，登录失败）→ 重新启用 A（旧会话仍 `401`，新登录成功）→ 重置 A 密码（旧会话 `401`，旧密码登录失败，新密码成功）→ 撤销 B 会话（B 的 `/me` `401`）。
3. 迁移在既有库上可重复执行验证：`V004` 只执行一次，重复执行报列已存在属预期。

## 不在本次范围

- 管理界面（当前用 HTTP 调用）、账号操作审计表、登录限速、密码复杂度策略配置化。
- 把会话改为 JDBC 存储（进程重启仍会登出，与现有文档一致）。
