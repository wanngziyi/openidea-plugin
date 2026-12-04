# SQL Trace for OpenIDEA

简体中文 | [English](README.en.md)

SQL Trace 是一个 OpenIDEA 运行时 SQL 追踪插件。它通过 Java Agent 在 JDBC 驱动边界采集应用实际执行的 SQL、绑定参数、耗时、异常和批处理信息，并在独立面板中展示，无需开启框架 DEBUG 日志。

- 插件 ID：`aohan.sql-trace`
- 当前版本：`0.1.0`
- OpenIDEA 插件 API：`^1.19`
- 许可证：Apache-2.0

## 功能

- 查看 SQL 模板、绑定参数、耗时、执行结果和异常。
- 展示参数替换后的可读 SQL，同时保留原始模板作为准确来源。
- 支持批处理按参数组展开。
- 明确标记缺失参数、截断、流/LOB、未知类型和不完整的 SQL 还原。
- 独立 SQL 面板，可按会话、数据库、结果和文本筛选。
- 本机回环通信；不上传 SQL，不连接业务数据库，不执行 SQL。
- 普通本地 Java Run / Debug 自动加载 Agent；必须确认连接会话后才传输 SQL 参数。

## 支持范围

| 项目 | 支持情况 |
| --- | --- |
| OpenIDEA | 0.1.57，插件 API 1.19 |
| 数据库 | MySQL Connector/J、PostgreSQL JDBC |
| 框架 | MyBatis、MyBatis-Plus、tk.mybatis、MyBatis-Flex、Hibernate、JdbcTemplate、原生 JDBC |
| Java | JDK 8、11、17、21 |
| 启动方式 | IDE 内本机 Application、Spring Boot、JAR Application 的 Run / Debug |
| 构建工具 | Maven；首版不包含 Gradle 自动集成 |
| 远程运行 | 不支持远程宿主、容器和外部终端中的自动注入 |

框架支持来自 JDBC 驱动边界采集，不依赖框架日志或 MyBatis 插件。集成测试只验证已列出的数据库驱动和框架组合。

## 工作原理

```text
Java / Spring Boot application
            │
            ▼
      SQL Trace Java Agent
            │ captures JDBC calls after explicit connection
            ▼
  127.0.0.1 WebSocket session
            │
            ▼
  OpenIDEA SQL Trace panel
```

Agent 在应用启动时安装驱动级探针并发布 owner-only 会话描述文件。用户确认连接后，OpenIDEA 通过本机随机端口订阅 SQL 事件。SQL 参数不会在确认连接前发送给面板。

## 安装与使用

### OpenIDEA 插件市场

首次市场登记已通过并合并，官方市场索引正在发布。索引完成后可在 **设置 → 插件 → 插件市场** 中安装。

### 本地构建包

从 GitHub Release 下载 `aohan.sql-trace-<version>.oiplugin`，然后在 OpenIDEA 中选择 **从插件包文件安装**。

### 1. 授权

在 **设置 → 插件** 中启用 SQL Trace，并确认以下权限：

| 权限 | 用途 |
| --- | --- |
| `java.agent` | 在本机 Java Run / Debug 中加载 JDBC 观察 Agent |
| `project.read` | 只显示属于当前项目的 SQL 会话，避免不同项目混用数据 |
| `events` | 监听会话文件变化和 WebSocket 就绪事件 |
| `net:127.0.0.1` | 连接本机会话，不访问外部网络 |
| `fs.read:~/.openidea-sql-trace/sessions` | 读取插件自己的 owner-only 会话描述文件 |
| `clipboard`（可选） | 仅在用户主动点击复制时写入剪贴板 |

### 2. 启动应用

启用插件并授权 `java.agent` 后，在本机 Java / Spring Boot / JAR Application 配置中直接使用普通 **运行** 或 **调试**。已经运行的 JVM 需要下一次启动才会加载 Agent。

启动控制台应出现：

```text
SQL_TRACE_AGENT_READY protocol=1
```

### 3. 连接会话

打开底部 **SQL Trace** 工具窗口，选择应用会话并确认连接。确认后，执行中的 JDBC 调用才会采集 SQL 和参数。

### 4. 查看 SQL

选中执行记录，可查看：

- SQL：参数替换后的可读展示文本；
- 模板：JDBC 实际接收的 SQL 模板；
- 参数：每次绑定方法、类型、值和采集警告；
- 异常：执行异常；
- 批处理：各参数组及对应结果。

## Maven 应用与测试

IDE 内普通 Run / Debug 会自动加载 Agent。以下场景仍需显式集成：

- Spring Boot Maven goal：通过 `spring-boot.run.agents` 添加插件包内的 `agent/sql-agent.jar`。
- Surefire / Failsafe：在 forked JVM 的 `argLine` 中追加 `-javaagent:<JAR 绝对路径>`。
- 自定义 Maven profile：保留已有 Agent、JaCoCo、调试参数和 JVM 参数。

只设置 `MAVEN_OPTS` 不会自动把 Agent 加入应用或测试子 JVM；`forkCount=0` 不产生可用于注入的子 JVM。SQL Trace 不会修改业务 `pom.xml`、DataSource 或日志级别。

## 构建

需要：

- Rust，并安装 `wasm32-wasip2` target；
- JDK；
- Maven；
- Node.js。

在 `sql-trace/` 目录执行：

```sh
rustup target add wasm32-wasip2
bash scripts/build.sh
```

构建产物：

```text
dist/plugin.wasm
agent/sql-agent.jar
web/
dist/aohan.sql-trace-0.1.0.oiplugin
```

OpenIDEA SDK 固定在本仓库的 `vendor/openidea-plugin/`，来源和版本见 `vendor/openidea-plugin/UPSTREAM.md`。

## 测试

基础回归：

```sh
cargo test --locked --lib
mvn -B -ntp -f sql-agent/pom.xml test
npm run typecheck
npm test
node scripts/test-discovery.mjs
```

完整框架和数据库矩阵需要准备隔离的 MySQL / PostgreSQL 环境：

```sh
mvn -B -ntp -f integration-tests/pom.xml install -DskipTests
node scripts/test-matrix.mjs
node scripts/test-launchers.mjs
node scripts/test-transport.mjs
node scripts/test-wire.mjs
node scripts/test-jdk.mjs
node scripts/test-performance.mjs
```

隔离测试数据使用 `sql_trace_it`、`sql_trace_test` 和 `sql_trace_probe`。真实矩阵、性能压测和原生 UI 验收需单独执行，不能用单元测试或合成事件代替。

## 安全与隐私

- 仅使用 `127.0.0.1` 回环 WebSocket，不上传 SQL 或参数。
- 会话文件位于 `~/.openidea-sql-trace/sessions`，目录权限为 owner-only。
- 认证 token 不写入日志，也不会发送给 Web 面板。
- SQL 参数可能包含敏感业务数据，连接会话前会明确提示。
- 历史仅保存在插件内存中，上限为 2,000 条或 16 MiB，插件重载后清空。
- 不读取结果集、不自动执行 SQL、不自动提交事务。
- JDBC 执行成功不代表事务提交成功。

## SQL 还原边界

展示 SQL 是 JDBC 模板和绑定参数的重建结果，不是数据库网络协议原文，不保证可直接重放。

- 流、LOB、未知类型、缺失参数和截断内容会明确标记为部分还原。
- 不会为了展示而读取流、LOB 或重新调用 setter。
- `setObject` 只在能够确认目标类型不会改变绑定值时完整展示；未验证的转换保留原始调用和警告。
- 直接 SQL 和批处理中的截断均保留状态，不会伪装为完整 SQL。

## 限制

- 首版只支持 MySQL 和 PostgreSQL 驱动。
- Gradle、远程项目、容器和外部终端不在自动注入范围内。
- 不采集 SQL 执行结果集。
- 不提供事务提交结果。
- 插件重载会清空内存历史。

## 目录

```text
src/                 Rust / WASM 插件主体
web-src/             Web 面板源码
sql-agent/           Java JDBC Agent
integration-tests/   数据库与框架集成 fixture
scripts/             构建、打包和测试脚本
vendor/              固定版本 OpenIDEA Rust SDK
plugin.toml          OpenIDEA 插件清单
```

## 许可证

[Apache License 2.0](LICENSE)。第三方组件见 [NOTICE.md](NOTICE.md)。
