# ProofFlow Investigator

ProofFlow 帮助客服整理售后争议的证据和缺口，生成带版本引用的调查报告，供人工审核。

## 项目结构

根目录的 `Makefile`、`compose.yaml` 和 `.github/workflows/` 分别提供任务命令、容器编排和 CI 配置。

| 目录 | 用途 |
| --- | --- |
| [`apps/frontend/`](apps/frontend) | Vue 3 + Vite 前端，从 [main.js](apps/frontend/src/main.js) 启动，工单页面和 API 调用在 [src/cases/](apps/frontend/src/cases) |
| [`apps/business-api/`](apps/business-api) | Java 21 + Spring Boot，负责工单领域逻辑、HTTP API 和审计 |
| [`apps/agent-service/`](apps/agent-service) | Python + FastAPI，从 [main.py](apps/agent-service/proofflow_agent/main.py) 进入，依赖由 uv 管理，测试在 [tests/](apps/agent-service/tests) |
| [`contracts/`](contracts) | 公开 HTTP API 的 [OpenAPI](contracts/openapi/public.yaml)、事件信封 Schema 与示例 |
| [`infra/minio/`](infra/minio) | 从固定版本的社区版源码构建 MinIO |
| [`examples/casegym/`](examples/casegym) | 序列号争议的合成开发样例 |
| [`tests/integration/`](tests/integration) | 验证 Compose 启动后的跨服务 HTTP 路径 |
| [`docs/`](docs) | 项目设计与技术文档 |

源码、依赖配置和单元测试与各自的服务放在一起。

Java 的 Maven 模块位于 [`apps/business-api/`](apps/business-api)，源码放在 `src/main/java`。从 [`BusinessApplication`](apps/business-api/src/main/java/com/proofflow/business/BusinessApplication.java) 启动应用，工单状态流转和审计由 [`CaseService`](apps/business-api/src/main/java/com/proofflow/business/cases/CaseService.java) 管理，HTTP 接口由 [`CaseController`](apps/business-api/src/main/java/com/proofflow/business/cases/CaseController.java) 提供。Java 测试在 [`src/test/java`](apps/business-api/src/test/java)。

如果本地有 `.worktrees/`，其中的目录是独立的 Git checkout，各自包含对应分支的源码。旧分支可能仍把 `business-api/` 放在根目录。用 `git worktree list` 查看 checkout 路径和分支，用 `git branch --show-current` 确认当前分支。

## 本地启动

Windows 端需要联调 MySQL、MinIO、OCR、DeepSeek 和工作台时，参见[本机持久化联调](docs/local-stack.md)。

Windows、Linux 和 macOS 共用仓库根目录的 `Makefile`。安装 GNU Make 与 Docker Compose v2 后，运行 `make help` 查看命令。

运行 `make up` 启动整套服务，默认访问 `http://127.0.0.1:8080/`。运行 `make stop` 停止服务并保留数据卷。需要前端热更新时，参见[工单联调指南](docs/case-api.md)。

首次启动前，在仓库根目录复制环境文件。Windows PowerShell 执行 `Copy-Item .env.example .env`，Linux 和 macOS 的 shell 执行 `cp .env.example .env`。已有 `.env` 时保留现有文件。然后运行：

```powershell
make config
make up
docker compose ps
```

运行 `make` 或 `make build` 只构建镜像。

需要 Docker 与 Compose v2。也可以在仓库根目录直接运行下列命令（POSIX shell）：

```sh
cp .env.example .env
docker compose config --quiet
docker compose up --build --wait
curl --fail http://127.0.0.1:8080/api/v1/health
docker compose ps
```

在浏览器打开 <http://127.0.0.1:8080/>。修改 `PROOFFLOW_WEB_PORT` 时同步调整访问地址。默认启动使用内存工单和附件仓储。要在重启后保留工单和附件，按[持久化指南](docs/superpowers/specs/2026-11-26-evidence-mysql-schema.md#使用-compose-启用持久化)启用 MySQL 和 MinIO。`.env.example` 中的密码用于本地演示。

## 单模块检查

完整命令、测试边界和 CI 排查见[测试指南](docs/testing.md)。

本地和 CI 都通过 `make test` 运行 Java 和 Agent 测试，以及前端 lint、单元测试和构建。本地首次运行前先执行 `npm --prefix apps/frontend ci` 安装前端依赖。前端检查也可单独运行 `make test-frontend`。Agent 测试需要 Python 3.12 和 uv，uv 会创建虚拟环境并按 `uv.lock` 同步测试依赖。

```sh
(cd apps/business-api && mvn test)
(cd apps/frontend && npm ci && npm run lint && npm run test && npm run build)
(cd apps/agent-service && uv run --locked pytest)
```

Java 需要 JDK 21 和 Maven，前端需要 Node.js 22.12 或更新版本，Agent 容器使用 Python 3.12。单独开发前端时，在 `apps/business-api/` 运行 `mvn spring-boot:run`，再在 `apps/frontend/` 运行 `npm run dev`。

修改 Agent 的 `pyproject.toml` 后，在 `apps/agent-service/` 运行 `uv lock`，将更新后的 `uv.lock` 一并提交。Docker 构建从同一份锁文件安装运行依赖。

## GitHub Actions

向 `main` 提交 PR 或推送时，GitHub Actions 在 Linux 和 macOS 上运行 `make test`。Linux 还会启动 Compose，并运行 `make test-integration` 和 `make test-case-integration`。启动或测试失败时，容器日志会记录到 Actions；测试结束后，runner 清理临时容器和数据卷。

本地也可以在 `make up` 成功后运行 `make test-integration`。它向前端发送真实 HTTP 请求，验证首页和转发给 Java 后端的健康接口。默认地址为 `http://127.0.0.1:8080`，自定义端口时可用环境变量 `PROOFFLOW_SMOKE_URL` 指定完整地址。

## 实现顺序

第一阶段从 Java 工单模块开始，建立租户授权、版本更新和审计，再接入证据、对象存储与 OCR。随后用 Python 自研 Runtime、Planner、Tool Registry、Context Builder、Skill Loader、Evidence Verifier 和 Checkpoint 适配器。Java 统一写入 MySQL，Python 通过 Java 内部 API 查询业务数据和提交命令。独立 Agent 和 OCR worker 随持久任务队列接入，CaseGym 随调查流程加入回放、故障注入和评分。
