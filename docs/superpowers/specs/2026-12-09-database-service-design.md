# `business-api` 数据库执行服务设计（`com.proofflow.business.db`）

> 审批通过并同步最新 `origin/main`（`ca50f7c`）后，本文档将在 PR 1 中落库至 `docs/superpowers/specs/2026-12-09-database-service-design.md`。

## 1. 背景与意图

当前 `apps/business-api` 只引入了 `mysql-connector-j` 驱动，未接入连接池与统一 SQL 执行层，导致两个明显问题：

1. **底层原语泄漏与重复样板**：`MySqlCaseRepository`、`MySqlEvidenceMetadataRepository`、`MySqlStaffAccountRepository`、`MySqlCaseConfiguration`、`PersistentEvidenceConfiguration` 共 5 个类直接依赖 `javax.sql.DataSource` 与 `java.sql.*`（`Connection`、`PreparedStatement`、`ResultSet`、`SQLException`），重复编写“获取连接 → 拼装 SQL / `1..N` 位置参数 → 遍历 `ResultSet` → 手动 `setAutoCommit(false)` / `commit` / `rollback`”。
2. **数据转换与错误判定分散**：`UUID <-> BINARY(16)` 存在 Java `ByteBuffer` 与 SQL `UUID_TO_BIN(?)` 两套写法；`Instant <-> DATETIME(6)` 微秒截断、MySQL `1062`（`SQLState 23000`）唯一键冲突识别、启动期 `SELECT ... LIMIT 0` 表结构探针散落在各个业务包中；同时每次请求通过 `MysqlDataSource` 直接新建物理连接，缺少连接池管理。

**设计目标**：在 `apps/business-api` 内建立高内聚、低耦合的 `com.proofflow.business.db` 模块，底层直接复用 Spring Boot 官方成熟的连接池与命名参数/事务基础设施（不重造基建轮子），向上提供简洁、高可读的领域化数据库执行门面，使 **`db` 包以外的任何代码永远不再直接触碰 `DataSource`、`java.sql.*` 或 Spring JDBC 底层 API**。

---

## 2. 目标、非目标与反目标

- **目标（Goals）**
  - 用 `spring-boot-starter-jdbc`（HikariCP + `NamedParameterJdbcTemplate` + `DataSourceTransactionManager` / `TransactionTemplate`）替代裸 `MysqlDataSource` 单次物理连接。
  - 统一通过命名参数（`:tenantId`、`:caseId`）或列名映射（`insert` / `insertIgnoreDuplicate`）绑定参数，彻底消除 `1..N` 位置下标魔数。
  - 在 `db` 包内一次性封装 `UUID <-> BINARY(16)`、`Instant <-> UTC DATETIME(6)`（微秒精度）、UTF-8 定长字节校验及 MySQL `1062` 唯一键冲突归类。
  - 提供启动期表/列探针方法，消除 `@Configuration` 类中手写 `Connection` 与探测 SQL 的代码。
  - 保持默认内存模式（`proofflow.cases.repository` 未设为 `mysql` 时）无需任何数据库配置即可正常启动与测试。
- **非目标（Non-Goals）**
  - 不修改任何现有 MySQL 表结构或 `V001`–`V005` SQL 迁移脚本。
  - 不改变现有 HTTP 接口行为、仓储接口契约（`CaseRepository`、`EvidenceRepository`、`StaffAccountRepository`）及环境变量名（`PROOFFLOW_CASES_MYSQL_*`）。
  - 不在本次引入 Flyway 或自动建表（保持与现有部署和迁移流程一致，避免单个任务范围膨胀）。
- **反目标（Anti-Goals）**
  - **严禁底层泄漏**：`com.proofflow.business.db` 之外绝不允许出现 `java.sql.*`、`javax.sql.DataSource`、`org.springframework.jdbc.*` 或 `com.zaxxer.hikari.*` 引用（通过自动化架构边界测试强制守卫）。
  - **严禁过度设计成自研 ORM**：不发明动态 DSL 或复杂查询构建器；多条件查询与乐观锁条件更新继续保留清晰可读的命名参数 SQL。

---

## 3. 备选方案与取舍

| 方案 | 做法 | 取舍结论 |
| :--- | :--- | :--- |
| **A. `spring-boot-starter-jdbc` 底盘 + `com.proofflow.business.db` 门面（已选定）** | 底层复用 HikariCP、`NamedParameterJdbcTemplate` 与 `TransactionTemplate`；对外只暴露 `DatabaseService`、`DbParams`、`DbRow` 与统一异常 | **采用**。成熟基建零重复造轮子，同时将底层 JDBC 与框架细节严格封死在 `db` 包内，可读性与可测试性最佳 |
| **B. 零新增依赖，手写命名参数解析与 `ThreadLocal` 事务** | 基于现有 `MysqlDataSource` 自研 `:param` 词法替换与事务传递 | **放弃**。需要自己处理 SQL 字面量冒号转义与连接复用边界，且仍缺连接池，属于低收益造轮子 |
| **C. 引入 JPA / MyBatis** | 用实体映射或 XML/注解 Mapper 接管数据层 | **放弃**。乐观锁行数判定（`version = :expectedVersion`）、`BINARY(16)` 主键和 `session_epoch + 1` 原子更新用显式 SQL 更直观，当前 4 张表无需重型 ORM |

---

## 4. 模块与接口设计

### 4.1 Spring Boot 自动配置隔离

引入 `spring-boot-starter-jdbc` 后，为防止默认内存模式启动时触发全局数据源检查失败，在 `apps/business-api/src/main/resources/application.yml` 的 `spring.autoconfigure.exclude` 中排除 `org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration`。

仅当 `proofflow.cases.repository=mysql` 时，由 `com.proofflow.business.db.MySqlDatabaseConfiguration` 显式装配唯一的对外 Bean：
- `@Bean(destroyMethod = "close") CloseableDatabaseService databaseService(Environment environment)`
- **不向 Spring 容器注册 `DataSource`、`JdbcTemplate` 或 `PlatformTransactionManager` Bean**（`HikariDataSource`、`NamedParameterJdbcTemplate` 与 `TransactionTemplate` 全部作为 `JdbcDatabaseService` 的内部私有成员创建并在 `close()` 时销毁）。
  - **收益 1（架构零泄漏）**：外部类即使想通过 `@Autowired DataSource` 或 `@Autowired JdbcTemplate` 绕过门面也拿不到底层 Bean；同时不会意外触发 Actuator 的 `DataSourceHealthContributorAutoConfiguration` 改变 `/actuator/health` 行为。
  - **收益 2（双 PR 平滑过渡）**：PR 1 引入 `MySqlDatabaseConfiguration` 时，与尚未迁移的 `MySqlCaseConfiguration.caseMySqlDataSource` 零 Bean 冲突，PR 1 可独立通过包含 `make test-evidence-integration` 在内的全部 CI；PR 2 再移除旧 `caseMySqlDataSource` 并完成全量切换。

同时提供静态工厂 `DatabaseService.fromMySql(String url, String user, String password)` 返回 `CloseableDatabaseService`（读取或校验 `jdbc:mysql://` 前缀），消除现有 3 个 MySQL 测试类中重复的 `Class.forName("com.mysql.cj.jdbc.MysqlDataSource")` 反射样板。

### 4.2 核心 API（`com.proofflow.business.db`）

1. **`DatabaseOperations`、`TransactionOperations` 与 `DatabaseService`**
   ```java
   public interface DatabaseOperations {
       <T> Optional<T> queryOne(String sql, DbParams params, DbRowMapper<T> mapper);
       <T> List<T> queryList(String sql, DbParams params, DbRowMapper<T> mapper);
       int update(String sql, DbParams params);
       void insert(String table, DbParams columns);
       boolean insertIgnoreDuplicate(String table, DbParams columns);
   }

   public interface TransactionOperations extends DatabaseOperations {
       void markRollbackOnly();
   }

   public interface DatabaseService extends DatabaseOperations {
       <T> T inTransaction(Function<TransactionOperations, T> work);
       void verifyTableColumns(String table, List<String> columns);
   }

   public interface CloseableDatabaseService extends DatabaseService, AutoCloseable {
       @Override
       void close();
   }
   ```
   - `insert(table, columns)` 与 `insertIgnoreDuplicate(table, columns)`：校验表名与列名符合 `^[a-z][a-z0-9_]*$`，按 `DbParams` 插入顺序生成 `INSERT INTO <table> (c1, c2, ...) VALUES (:c1, :c2, ...)` 执行。`insertIgnoreDuplicate` 遇到唯一键冲突时返回 `false`；`insert` 遇到唯一键冲突时抛出 `DuplicateEntryException`。
   - `queryOne`：0 行返回 `Optional.empty()`，1 行返回映射结果，超过 1 行抛出 `DatabaseAccessException`。
   - `inTransaction(Function<TransactionOperations, T>)`：基于 `TransactionTemplate` 执行闭包；闭包抛出任何异常或显式调用 `tx.markRollbackOnly()` 时回滚事务，正常返回且未标记回滚时提交事务。
   - `verifyTableColumns(table, columns)`：校验标识符符合 `^[a-z][a-z0-9_]*$`（非空列列表），执行 `SELECT col1, col2, ... FROM table LIMIT 0`，失败时抛出 `DatabaseAccessException`。

2. **`DbParams`（有序命名参数与统一类型编码）**
   - `DbParams.empty()`、`DbParams.of(String name, Object value)`
   - `.add(String name, Object value)`：绑定字符串、整数、长整型、布尔值或 `null`
   - `.uuidBytes(String name, UUID value)`：非空 `UUID` 转为大端 16 字节 `byte[16]`（对应 MySQL `BINARY(16)`）
   - `.utcMicros(String name, Instant value)`：非空 `Instant` 截断至 `ChronoUnit.MICROS` 并转为 UTC `LocalDateTime`（对应 MySQL `DATETIME(6)`）
   - `.utf8Bytes(String name, String value)`：非空字符串按 UTF-8 编码为 `byte[]`

3. **`DbRow` 与 `DbRowMapper<T>`**
   - `@FunctionalInterface public interface DbRowMapper<T> { T map(DbRow row); }`（无受检 `SQLException`）
   - `DbRow` 方法：`string(col)`（要求非 null）、`nullableString(col)`、`longValue(col)`、`intValue(col)`、`bool(col)`、`uuidBytes(col)`（从 16 字节 `byte[]` 还原 `UUID`）、`utcInstant(col)`（从 `LocalDateTime` 按 UTC 还原 `Instant`）、`utf8String(col)`（从 `byte[]` 按 UTF-8 还原 `String`）。

4. **异常层次与既有测试兼容**
   - `DatabaseAccessException extends RuntimeException`：提取底层最具体的 `SQLException`（若存在）作为直接 `cause`，并提供 `Throwable rootDatabaseCause()`。
     - 这样既满足既有 `MySqlCaseRepositoryTest` / `MySqlEvidenceMetadataRepositoryTest` 对 `.hasCauseInstanceOf(SQLException.class)` 的断言（仓储层捕获 `DatabaseAccessException e` 后包装领域异常 `new EvidenceStorageException(msg, e.getCause() != null ? e.getCause() : e)` 时，`cause` 仍为底层 `SQLException`），又不把 `SQLException` 类型暴露到外部包的 `import` 中！
   - `DuplicateEntryException extends DatabaseAccessException`：当 Spring 识别为 `DuplicateKeyException` 或底层 `SQLException` 满足 `errorCode == 1062 && "23000".equals(sqlState)` 时抛出，供 `MySqlStaffAccountRepository` 直接转换为 `DuplicateStaffAccount`。

---

## 5. 各调用方迁移映射

| 原文件 | 迁移后变化 |
| :--- | :--- |
| `MySqlCaseConfiguration` | 移除数据源构建与 SQL 探针；改为注入 `DatabaseService`，调用 `db.verifyTableColumns("case_records", ...)` 与 `case_audit_entries`，构造 `new MySqlCaseRepository(db)` 与 `new MySqlStaffAccountRepository(db)` |
| `PersistentEvidenceConfiguration` | 移除 `DataSource` 与 `Statement`；改为注入 `DatabaseService`，调用 `db.verifyTableColumns("case_evidence", ...)`，构造 `new MySqlEvidenceMetadataRepository(db)` |
| `MySqlCaseRepository` | 构造函数改为接收 `DatabaseService`；全部 5 个查询/写入方法改用命名参数、`DbParams.uuidBytes`、`DbRow.uuidBytes` 与 `db.inTransaction(...)` |
| `MySqlEvidenceMetadataRepository` | 构造函数改为接收 `DatabaseService`；移除 `UUID_TO_BIN(?)`/`BIN_TO_UUID(...)` 字符串中转，统一用 `DbParams.uuidBytes` 与 `DbRow.uuidBytes` |
| `MySqlStaffAccountRepository` | 构造函数改为接收 `DatabaseService`；`create` 用 `db.insert("staff_accounts", ...)` 捕获 `DuplicateEntryException`；其余更新/查询全部改用命名参数 `:username`、`:enabled`、`:passwordHash` |

---

## 6. 按“每约 500 行一个 PR”的拆分交付计划（Reviewer：`Lixiang9716`）

为控制审查粒度，整体工作拆为 **2 个顺序递进、各自独立通过全部 CI 的 PR**：

1. **PR 1（约 400–500 行）：引入 `com.proofflow.business.db` 核心服务与单元测试**
   - 提交本设计文档至 `docs/superpowers/specs/2026-12-09-database-service-design.md`。
   - `pom.xml` 引入 `spring-boot-starter-jdbc`，`application.yml` 排除 `DataSourceAutoConfiguration`。
   - 实现 `com.proofflow.business.db` 全套类（`DatabaseService`、`DatabaseOperations`、`TransactionOperations`、`DbParams`、`DbRow`、`DbRowMapper`、`DatabaseAccessException`、`DuplicateEntryException`、`JdbcDatabaseService`、`MySqlDatabaseConfiguration`）。
   - 编写完整的 `db` 模块单元测试（覆盖命名参数绑定、`insert` / `insertIgnoreDuplicate`、`1062` 唯一键识别、事务提交与异常回滚、`UUID` / `Instant` 编解码、表列探针及非法表名拦截），确保现有 67 项业务测试零回归。
   - 提交 PR 并指定 `Lixiang9716` 审查。
2. **PR 2（约 400–500 行）：迁移全部仓储与配置类 + 架构边界守卫测试**
   - 将 `MySqlCaseRepository`、`MySqlEvidenceMetadataRepository`、`MySqlStaffAccountRepository`、`MySqlCaseConfiguration`、`PersistentEvidenceConfiguration` 及对应 MySQL 集成测试全部切换至 `DatabaseService`。
   - 新增 `DatabaseBoundaryTest`：扫描 `apps/business-api/src/main/java` 下除 `com.proofflow.business.db` 以外的所有源码文件，断言零出现 `java.sql.`、`javax.sql.`、`org.springframework.jdbc.`、`com.zaxxer.hikari.`。
   - 跑通全量单元与集成测试，提交 PR 并指定 `Lixiang9716` 审查。

---

## 7. 我代你拍板的实现细节（Builder Calls）

1. **私有化封装 `HikariDataSource`（不作为 Spring `@Bean` 暴露）**：既防止外部绕过 `DatabaseService` 注入 `DataSource`/`JdbcTemplate`，又避免 PR 1 与旧 `caseMySqlDataSource` 发生 `NoUniqueBeanDefinitionException` 冲突，也不影响现有 `/actuator/health` 语义。
2. **统一事务闭包签名为 `inTransaction(Function<TransactionOperations, T>)`**：`TransactionOperations` 继承 `DatabaseOperations` 并额外提供 `markRollbackOnly()`，避免泛型擦除重载冲突。
3. **连接池参数与关闭语义**：`HikariDataSource` 默认采用轻量保守参数（`maximumPoolSize=10`、`connectionTimeout=5000ms`、`initializationFailTimeout=-1` 延迟到 `verifyTableColumns` 明确报出可读的迁移提示），并由 `CloseableDatabaseService.close()` 统一释放。
