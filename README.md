# MultiCloudDrive

基于虚拟文件系统的异构云存储聚合平台。

平台采用前后端分离单体架构，将本地磁盘、S3/MinIO 对象存储与 WebDAV/OpenList 桥接节点抽象为统一逻辑虚拟目录树（VFS），规划提供异构存储源管理、智能写入路由上传、HTTP `Range` 在线流式预览、虚拟回收站与操作快照一键回滚、跨源三级漏斗精确查重及多云监控统计看板。

## 技术栈

- **后端**：Java 21 LTS、Spring Boot 3.5.9、MyBatis-Plus 3.5.19、PostgreSQL 16、Flyway、Maven
- **前端**：Vue 3、Vite、TypeScript、Element Plus、Vue Router、Pinia、Axios、ECharts
- **本地容器**：Docker Compose（PostgreSQL 16 默认启用；MinIO 与 OpenList 按 `test-storage` profile 按需启用）

## 目录结构

```text
MultiCloudDrive/
├── back/                     # Spring Boot 3 后端工程（端口 8088）
│   └── src/main/
│       ├── java/com/multiclouddrive/
│       │   ├── common/       # 统一响应、全局异常、健康探活接口
│       │   ├── config/       # MyBatis-Plus、CORS、加密属性配置
│       │   ├── security/     # 凭证 AES-256-GCM 加解密模块（预留）
│       │   ├── storage/      # 异构存储适配器抽象与实现（预留）
│       │   ├── source/       # 存储源管理与存量扫描（预留）
│       │   ├── vfs/          # 逻辑虚拟目录树与流式传输（预留）
│       │   ├── recycle/      # 虚拟回收站与彻底销毁（预留）
│       │   ├── snapshot/     # 操作快照与一键回滚（预留）
│       │   ├── dedup/        # 三级漏斗精确查重与清洗（预留）
│       │   └── dashboard/    # 多云监控统计看板（预留）
│       └── resources/
│           ├── application.yml
│           ├── application-local.yml.example
│           └── db/migration/V1__init_schema.sql
├── front/                    # Vue 3 + Vite + TypeScript 前端工程（端口 5173）
├── docker-compose.yml        # 本地数据库与可选测试存储源编排
├── .env.example              # 环境变量脱敏模板
└── .editorconfig
```

## 快速启动

### 1. 准备环境变量模板

```bash
cp .env.example .env
```

按需修改 `.env` 中的数据库口令及主密钥。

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

- 存储源敏感连接参数（`AccessKey`、`SecretKey`、WebDAV 密码等）规划采用 `AES-256-GCM` 密文落库，加密主密钥通过环境变量 `MCD_CRYPTO_MASTER_KEY`（32 字节 Base64 编码）注入。
- 本地生成主密钥示例：

```bash
openssl rand -base64 32
```

- 本地覆盖配置文件可复制 `back/src/main/resources/application-local.yml.example` 为同目录下的 `application-local.yml`，该文件已被 `.gitignore` 忽略。

## 开发与测试命令

```bash
# 后端编译与测试（需 PostgreSQL 容器处于 healthy 状态）
cd back && mvn test

# 前端类型检查与生产构建
cd front && pnpm run type-check && pnpm run build
```

> **独立测试库说明**：自动化测试（`test` profile）默认连接 `TEST_DB_NAME`（默认 `multiclouddrive_test`），避免污染开发库数据与加密主密钥。全新空数据卷启动时由 `docker/postgres/01-create-test-db.sql` 自动创建；若本地已存在旧 `mcd_pg_data` 数据卷，先执行 `docker compose up -d postgres` 同步环境变量，再手动补建一次测试库：
>
> ```bash
> docker exec -i mcd-postgres sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB"' < docker/postgres/01-create-test-db.sql
> ```
