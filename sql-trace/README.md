# SQL Trace for OpenIDEA

Rust / WASM 插件主体、Java JDBC Agent 和独立 SQL 面板。

插件 ID 为 `aohan.sql-trace`；图标、工具窗口、运行菜单及本机采集命名统一为 SQL Trace。

首版面向 MySQL Connector/J 与 PostgreSQL JDBC。MyBatis、MyBatis-Plus、tk.mybatis、MyBatis-Flex、Hibernate、JdbcTemplate 和原生 JDBC 都通过驱动边界采集；兼容性以集成测试报告为准，不仅靠框架继承关系推断。

## 构建

本插件位于 `sql-trace/`；以下构建、使用和测试命令均在该目录内执行，不在上一级插件总目录执行。

需要 Rust（`wasm32-wasip2`）、JDK、Maven、Node.js：

```sh
rustup target add wasm32-wasip2
bash scripts/build.sh
```

生成 `dist/plugin.wasm`、`agent/sql-agent.jar`、`web/` 与 `dist/aohan.sql-trace-0.1.0.oiplugin`。

官方 SDK 固定在 `vendor/openidea-plugin`，来源见其 `UPSTREAM.md`。WIT API 为1.19，清单要求`^1.19`；是否能在具体OpenIDEA版本加载，以宿主安装校验和实际面板验证为准。

## 本地使用

```sh
python3 scripts/link.py
```

在 OpenIDEA **设置 → 插件** 中查看本地链接插件并授权。该脚本只写官方开发链接清单，不替用户批准权限。

也可用 **从插件包文件安装** 安装 `.oiplugin`，不要同时链接和安装同一id的两份插件。

1. 启用插件并授权 `java.agent` 后，在本机 Java / Spring Boot / JAR Application 配置中直接点击普通 **运行 / 调试**，Agent 自动加载，无需专用菜单。
2. 启动控制台应出现 `SQL_TRACE_AGENT_READY protocol=1`。打开底部 SQL Trace 窗口自动发现会话，也可点击刷新。
3. 选择应用，确认本会话显示参数并连接。
4. 执行业务请求，选中SQL查看模板、参数、展示文本和异常。

已经运行的 JVM 不会因插件升级自动加载 Agent，下一次启动才应用。首次尚未启动 Agent 时没有会话目录是正常空态，不需要手动建目录；出现 `SQL_TRACE_AGENT_INIT_FAILED` 时检查错误类型。JAR 更新后需要重新授权 Agent 哈希。

开发阶段仍使用首个版本号 `0.1.0`，每次重新打包会覆盖同名包，不创建 0.1.1、0.1.2 等临时版本。工具栏使用纯填充的数据库执行标记和 `currentColor`，不依赖宿主描边渲染。普通运行 / 调试自动加载 Agent；没有在线会话时仍可查看内存历史，但历史不代表应用仍在运行。Agent JAR 保持 0.1.0 原字节；通过宿主安装或回滚，不直接覆盖安装文件或写授权。

自动加载会在支持的本机启动中安装 JDBC 观察探针并启动回环会话服务；SQL 参数仍需用户确认连接后采集。禁用插件或撤销 `java.agent` 权限可停止后续启动的自动加载，不自动卸载当前 JVM 中已加载的 Agent。

旧版 SQL Log 使用不同 ID、协议和会话目录，不会自动迁移。首次安装新身份需要授权；不要在同一 JVM 混用两份 Agent。旧安装及运行中的旧会话不会因源码迁移被修改。

## Maven

Spring Boot Maven goals 用 `spring-boot.run.agents` 添加JAR；Surefire / Failsafe向forked测试JVM的`argLine`追加`-javaagent`。

保留已有Agent、JaCoCo、调试和JVM参数。显式POM/profile配置可能覆盖CLI属性。仅设置`MAVEN_OPTS`不代表应用子JVM有Agent；`forkCount=0`不支持测试子JVM注入。

插件不自动改业务`pom.xml`、DataSource或日志级别。

## 安全与边界

- 仅本机回环通信；会话文件位于用户目录的 `.openidea-sql-trace/sessions`，owner-only权限。
- SQL值仅在用户确认连接后采集传输；token不会交给Web面板或写入日志。
- 不连接业务数据库、不自动执行SQL、不采集结果集、不上传或自动持久化历史。
- 2,000条/16MiB的全插件内存历史；插件重载清空。
- 展示SQL不是数据库协议原文，不代表可无条件重放。
- 流/LOB、未知类型、缺失和截断都会明确标注；不会为还原而读取流或重调setter。
- `setObject`显式目标类型只在已确认不改值的绑定上完整展示；未验证的类型/精度转换保留调用入参和警告，不伪装为最终绑定值。
- 直接SQL和各批次的截断都会保留标记；批处理详情在打开对应页签时加载。
- JDBC执行成功不代表事务提交成功。
- Gradle、远程项目和容器启动集成不在首版范围。

## 测试

```sh
cargo test --locked --lib
mvn -B -ntp -f sql-agent/pom.xml test
npm run typecheck
npm test
node scripts/test-discovery.mjs
```

完整本地回归（需要隔离MySQL/PostgreSQL及已构建的fixture）：

隔离测试数据命名已统一为 `sql_trace_it`（库）、`sql_trace_test`（PostgreSQL用户）、`sql_trace_probe`（表）。首次运行矩阵前需准备这些名称的隔离环境；源码迁移不会修改已有旧测试库或业务库。

```sh
mvn -B -ntp -f integration-tests/pom.xml install -DskipTests
node scripts/test-matrix.mjs
node scripts/test-launchers.mjs
node scripts/test-transport.mjs
node scripts/test-wire.mjs
node scripts/test-jdk.mjs
node scripts/test-performance.mjs
```

Java8测试使用已校验发布者SHA256的Zulu Java8运行时，Agent仍由现代JDK以`release=8`编译；不把它称作已验证JDK8编译工具链。

真实数据库、框架矩阵和本地清单服务验收记录另行保存于本地设计目录，不以单元测试或合成事件代替。

`test-wire.mjs`使用合成会话验证宿主要求的二进制WebSocket帧，不访问业务数据库，不替代原生面板验收。
