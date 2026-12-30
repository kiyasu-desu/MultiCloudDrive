# MultiCloudDrive

基于虚拟文件系统的异构云存储聚合平台。

平台采用前后端分离单体架构，将本地磁盘、S3/MinIO 对象存储与 WebDAV/OpenList 桥接节点抽象为统一逻辑虚拟目录树（VFS）。目前已完成异构存储源管理、VFS 统一文件工作台（含智能写入路由上传与 HTTP `Range` 在线流式预览）、虚拟回收站与操作快照全五类操作一键回滚、跨源三级漏斗精确查重清洗及多云全景监控看板等核心功能闭环。

## 功能进展一览

| 模块 | 后端包 / 前端路由 | 当前状态 | 说明 |
| :--- | :--- | :---: | :--- |
| 凭证安全底座 | `security/` | 已实现 | `AES-256-GCM` 敏感连接参数加解密，主密钥由环境变量注入 |
| 异构存储适配器 | `storage/` | 已实现 | 统一 `StorageAdapter` 抽象，覆盖本地磁盘、S3/MinIO、WebDAV/OpenList |
| 异构存储源管理 | `source/` · `/sources` | 已实现 | 存储源 CRUD、启停、连通性预检、健康探活采样与存量文件幂等扫描 |
| VFS 统一文件工作台 | `vfs/` · `/vfs` | 已实现 | 目录浏览与面包屑、新建/重命名/批量移动防成环、智能路由上传、流式下载与 `Range` 在线预览 |
| 虚拟回收站 | `recycle/` · `/recycle?tab=recycle` | 已实现 | 批量软删除与历史子项隔离、列表筛选排序、默认/指定目录还原、三阶段引用计数安全销毁与清空 |
| 操作快照与回滚 | `snapshot/` · `/recycle?tab=snapshots` | 已实现 | 批次分页筛选、三态对照抽屉、可回滚预判与全 5 类操作（`MOVE` / `RENAME` / `SOFT_DELETE` / `RESTORE` / `DEDUP_CLEAN`）一键回滚 |
| 跨源精确查重 | `dedup/` · `/dedup` | 已实现 | 基于文件大小 → 首尾 4KB 快哈希 → 全量 SHA-256 的三级漏斗异步精确查重、冗余簇分页筛选、防整组全删安全清洗与 `DEDUP_CLEAN` 快照联动 |
| 多云全景监控看板 | `dashboard/` · `/dashboard` | 已实现 | 只读聚合总览 KPI、多源容量水位柱状图、7 大语义文件类型分布环形图、时间窗口健康与延迟趋势折线图（基于 ECharts 6 按需引入） |

## 技术栈

- **后端**：Java 21 LTS、Spring Boot 3.5.9、MyBatis-Plus 3.5.19、PostgreSQL 16、Flyway、MinIO Java SDK 8.5.17、Sardine WebDAV 5.13、Maven
- **前端**：Vue 3、Vite 8、TypeScript 5、Element Plus、Vue Router、Pinia、Axios、ECharts 6
- **测试工具链**：JUnit 5 / Spring Boot Test / Mockito（后端）；Vitest 5、`@vue/test-utils`、`happy-dom`（前端）
- **本地容器**：Docker Compose（PostgreSQL 16 默认启用；MinIO 与 OpenList 按 `test-storage` profile 按需启用）

## 目录结构

```text
MultiCloudDrive/
├── back/                             # Spring Boot 3 后端工程（默认端口 8088）
│   └── src/main/
│       ├── java/com/multiclouddrive/
│       │   ├── common/               # 统一响应、全局异常、健康探活接口
│       │   ├── config/               # MyBatis-Plus、CORS、定时健康巡检、异步线程池与加密属性配置
│       │   ├── security/             # 凭证 AES-256-GCM 加解密模块
│       │   ├── storage/              # 异构存储适配器抽象与 Local / S3 / WebDAV 实现
│       │   ├── source/               # 存储源管理、健康探活与存量扫描
│       │   ├── vfs/                  # 逻辑虚拟目录树、智能写入路由、双哈希与流式传输
│       │   ├── recycle/              # 虚拟回收站软删除、还原与三阶段物理销毁
│       │   ├── snapshot/             # 操作快照落库、三态对照查询与一键回滚
│       │   ├── dedup/                # 三级漏斗精确查重、冗余簇聚合查询与防全删安全清洗
│       │   └── dashboard/            # 多云全景监控看板只读聚合（总览、文件类型分布与健康趋势）
│       └── resources/
│           ├── application.yml
│           ├── application-local.yml.example
│           └── db/migration/V1__init_schema.sql
├── front/                            # Vue 3 + Vite + TypeScript 前端工程（默认端口 5173）
│   └── src/
│       ├── api/                      # 后端 REST 客户端与类型契约
│       ├── components/
│       │   ├── sources/              # 存储源表单抽屉与存量扫描弹窗
│       │   ├── vfs/                  # 移动目录树、上传队列与多类型在线预览弹窗
│       │   ├── recycle/              # 回收站面板、指定目录还原弹窗、快照列表与详情对照抽屉
│       │   ├── dedup/                # 三级漏斗总览、冗余簇管理面板与安全清洗确认弹窗
│       │   └── dashboard/            # ECharts 容器、KPI 概览卡、容量水位、文件类型分布与健康趋势面板
│       ├── router/                   # Vue Router 路由配置
│       ├── utils/                    # 校验、格式化、状态判定与 ECharts 按需注册/图表构建工具
│       └── views/                    # 各功能页面主视图
├── .github/
│   ├── scripts/                      # PR 标题/正文规范校验与安全脱敏扫描脚本
│   └── workflows/                    # CI 测试、PR 规范检查与安全脱敏守卫工作流
├── docker/postgres/                  # 独立测试库初始化脚本
├── docker-compose.yml                # 本地数据库与可选测试存储源编排
├── .env.example                      # 环境变量脱敏模板
└── .editorconfig
```

## 核心 REST API 概览

所有响应统一包装在 `ApiResponse<T>`（流式下载/预览接口除外）并严格脱敏，禁止暴露 `encrypted_config`、`object_key` 与明文凭据。

| 模块 | 基础路径 | 核心端点 |
| :--- | :--- | :--- |
| 健康探活 | `/api/v1/health` | `GET /api/v1/health` |
| 存储源管理 | `/api/v1/sources` | `GET /`、`GET /{id}`、`POST /`、`PUT /{id}`、`PATCH /{id}/status`、`DELETE /{id}`、`POST /test-connection`、`POST /{id}/test`、`POST /{id}/scan` |
| VFS 虚拟文件系统 | `/api/v1/vfs` | `GET /children`、`GET /directories`、`GET /nodes/{nodeId}`、`POST /mkdir`、`PATCH /rename`、`PATCH /move`、`POST /upload`、`GET /download/{nodeId}`、`GET /preview/{nodeId}` |
| 虚拟回收站 | `/api/v1/recycle` | `GET /`、`POST /soft-delete`、`POST /restore`、`POST /purge`、`POST /empty` |
| 操作快照与回滚 | `/api/v1/snapshots` | `GET /`、`GET /{batchId}`、`POST /{batchId}/rollback` |
| 跨源精确查重 | `/api/v1/dedup` | `POST /scan`、`GET /tasks`、`GET /tasks/{taskId}`、`GET /groups`、`POST /clean` |
| 多云全景监控看板 | `/api/v1/dashboard` | `GET /overview`、`GET /type-distribution`、`GET /health-trend` |

## 快速启动

### 1. 准备环境变量模板

```bash
cp .env.example .env
```

按需修改 `.env` 中的数据库口令、端口及主密钥。常用可配置变量如下（完整列表见 `.env.example`）：

| 变量名 | 默认值 | 说明 |
| :--- | :--- | :--- |
| `MCD_PG_PORT` / `DB_PORT` | `15432` | PostgreSQL 宿主机映射端口 / 后端连接端口 |
| `POSTGRES_DB` / `TEST_DB_NAME` | `multiclouddrive` / `multiclouddrive_test` | 开发库名与独立自动化测试库名 |
| `SERVER_PORT` | `8088` | Spring Boot REST 服务监听端口 |
| `MCD_CRYPTO_MASTER_KEY` | 无（需自行生成） | 32 字节 Base64 编码的 AES-256-GCM 主密钥 |
| `MCD_FRONT_HOST` / `MCD_FRONT_PORT` | `127.0.0.1` / `5173` | Vite 开发服务器监听地址与端口 |
| `MCD_CORS_ALLOWED_ORIGINS` | 空 | 可选，额外放行的 CORS Origin 列表（逗号分隔） |

### 2. 启动 PostgreSQL 16

```bash
docker compose up -d postgres
```

> **端口说明**：为规避部分 Windows 环境下 Hyper-V / WinNAT 动态保留端口段对 `5432` 的占用，PostgreSQL 默认宿主机映射端口为 **`15432`**（容器内仍为 `5432`），可通过 `.env` 中的 `MCD_PG_PORT` 与 `DB_PORT` 自定义。

如需同时启动本地 MinIO 与 OpenList 用于存储适配器联调，可启用 `test-storage` profile：

```bash
docker compose --profile test-storage up -d
```

默认端口一览：

| 服务 | 默认宿主端口 | 说明 |
| :--- | :--- | :--- |
| PostgreSQL 16 | `15432` | 业务数据库（容器内 `5432`） |
| Backend API | `8088` | Spring Boot REST 服务（探活：`/api/v1/health`） |
| Frontend Dev | `5173` | Vite 开发服务器（`/api` 代理至 `8088`） |
| MinIO（可选） | `9000` / `9001` | S3 API / 控制台（`test-storage` profile） |
| OpenList（可选） | `5244` | WebDAV 桥接网关（`test-storage` profile） |

### 3. 启动后端并执行数据库迁移

后端启动时会自动通过 Flyway 执行 `db/migration/V1__init_schema.sql` 完成 8 张核心表的初始化。

```bash
cd back
mvn spring-boot:run
```

验证探活接口：

```bash
curl http://localhost:8088/api/v1/health
```

### 4. 启动前端开发服务器

```bash
cd front
pnpm install
pnpm run dev
```

打开浏览器访问 `http://localhost:5173`。

## 安全与凭证管理

- 存储源敏感连接参数（`AccessKey`、`SecretKey`、WebDAV 密码等）已采用 `AES-256-GCM` 密文落库，加密主密钥通过环境变量 `MCD_CRYPTO_MASTER_KEY`（32 字节 Base64 编码）注入。
- 全部 REST 响应 DTO、日志与异常信息均严格脱敏，禁止输出明文凭证、密文、`object_key` 或主密钥；内联预览对高危类型执行降级并附带 `X-Content-Type-Options: nosniff`。
- 本地生成主密钥示例：

```bash
openssl rand -base64 32
```

- 本地覆盖配置文件可复制 `back/src/main/resources/application-local.yml.example` 为同目录下的 `application-local.yml`，该文件已被 `.gitignore` 忽略。

## 开发、测试与质量门禁命令

```bash
# 后端编译与全量测试（需 PostgreSQL 容器处于 healthy 状态；无外部 S3/WebDAV 环境时对应联调测试自动跳过）
cd back && mvn test

# 前端单元测试、组件挂载测试、类型检查与生产构建
cd front && pnpm run test && pnpm run type-check && pnpm run build

# 安全脱敏守卫检查（禁入库敏感文件与本机绝对路径扫描）
node .github/scripts/check-sanitization.mjs
```

> **独立测试库说明**：自动化测试（`test` profile）默认连接 `TEST_DB_NAME`（默认 `multiclouddrive_test`），避免污染开发库数据与加密主密钥。全新空数据卷启动时由 `docker/postgres/01-create-test-db.sql` 自动创建；若本地已存在旧 `mcd_pg_data` 数据卷，先执行 `docker compose up -d postgres` 同步环境变量，再手动补建一次测试库：
>
> ```bash
> docker exec -i mcd-postgres sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB"' < docker/postgres/01-create-test-db.sql
> ```
