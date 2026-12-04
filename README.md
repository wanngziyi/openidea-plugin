# OpenIDEA Plugins

简体中文 | [English](README.en.md)

面向 [OpenIDEA](https://github.com/l0ng-ai/openidea) 的插件集合。每个插件使用独立子目录，分别维护源码、构建配置、测试和发布资源。

## 插件

### SQL Trace

[SQL Trace](sql-trace/README.md) 是一个运行时 JDBC SQL 追踪插件。它通过 Java Agent 采集应用实际调用 JDBC 驱动时执行的 SQL 模板、绑定参数、耗时、异常和批处理信息，并在 OpenIDEA 的独立面板中展示。

- 插件 ID：`aohan.sql-trace`
- 当前版本：`0.1.0`（开发阶段）
- 数据库：MySQL、PostgreSQL
- 框架：MyBatis、MyBatis-Plus、tk.mybatis、MyBatis-Flex、Hibernate、JdbcTemplate、原生 JDBC
- Java：兼容 JDK 8 / 11 / 17 / 21
- 许可证：Apache-2.0
- 市场状态：社区登记 [PR #481](https://github.com/l0ng-ai/openidea-plugins/pull/481) 已合并，官方索引发布中

能力与安装细节见 [插件说明](sql-trace/README.md)。

## 仓库结构

```text
.
└── sql-trace/
    ├── src/                 # Rust / WASM 插件主体
    ├── web-src/             # SQL Trace Web 面板源码
    ├── sql-agent/           # Java JDBC Agent
    ├── integration-tests/   # 框架与 JDBC 集成测试
    ├── scripts/             # 构建、打包和测试脚本
    ├── vendor/              # 固定版本的 OpenIDEA Rust SDK
    └── plugin.toml          # OpenIDEA 插件清单
```

## 开发

各插件独立管理依赖和构建。SQL Trace 的构建与测试入口：

```sh
cd sql-trace
bash scripts/build.sh
```

构建需要 Rust（`wasm32-wasip2`）、JDK、Maven 和 Node.js。生成物不会提交到 Git：

```text
sql-trace/dist/plugin.wasm
sql-trace/agent/sql-agent.jar
sql-trace/web/
sql-trace/dist/aohan.sql-trace-0.1.0.oiplugin
```

## 发布

插件源码公开托管在本仓库，市场包通过 OpenIDEA 社区插件登记仓库发布。版本包需使用发布者 Ed25519 密钥签名，并附带 SHA-256 校验值。

## 许可证

本仓库采用 [Apache License 2.0](LICENSE)。第三方组件和固定 SDK 的来源见 [NOTICE](sql-trace/NOTICE.md)。安全问题请按 [安全策略](SECURITY.md) 私下报告。
