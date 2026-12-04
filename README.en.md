# OpenIDEA Plugins

[简体中文](README.md) | English

A collection of plugins for [OpenIDEA](https://github.com/l0ng-ai/openidea). Each plugin has its own directory with independent source, build configuration, tests, and release assets.

## Plugins

### SQL Trace

[SQL Trace](sql-trace/README.en.md) is a runtime JDBC SQL tracing plugin. A Java Agent captures the SQL templates, bound parameters, duration, errors, and batch information used by the application at the JDBC driver boundary, then displays them in a dedicated OpenIDEA tool window.

- Plugin ID: `aohan.sql-trace`
- Current version: `0.1.0` (development)
- Databases: MySQL and PostgreSQL
- Frameworks: MyBatis, MyBatis-Plus, tk.mybatis, MyBatis-Flex, Hibernate, JdbcTemplate, and plain JDBC
- Java: validated with JDK 8 / 11 / 17 / 21
- License: Apache-2.0
- Marketplace: community registry [PR #481](https://github.com/l0ng-ai/openidea-plugins/pull/481) is merged; the official index is being published

See the [plugin guide](sql-trace/README.en.md) for capabilities and installation details.

## Repository layout

```text
.
└── sql-trace/
    ├── src/                 # Rust / WASM plugin host
    ├── web-src/             # SQL Trace web panel
    ├── sql-agent/           # Java JDBC Agent
    ├── integration-tests/   # Framework and JDBC integration tests
    ├── scripts/             # Build, packaging, and test scripts
    ├── vendor/              # Pinned OpenIDEA Rust SDK
    └── plugin.toml          # OpenIDEA plugin manifest
```

## Development

Each plugin manages its own dependencies and build. Build and test SQL Trace with:

```sh
cd sql-trace
bash scripts/build.sh
```

The build requires Rust (`wasm32-wasip2`), a JDK, Maven, and Node.js. Generated files are not committed:

```text
sql-trace/dist/plugin.wasm
sql-trace/agent/sql-agent.jar
sql-trace/web/
sql-trace/dist/aohan.sql-trace-0.1.0.oiplugin
```

## Publishing

Plugin source is hosted publicly in this repository. Marketplace packages are listed through the OpenIDEA community plugin registry. Release packages must be signed with the publisher's Ed25519 key and pinned by SHA-256.

## License

This repository is licensed under the [Apache License 2.0](LICENSE). Third-party components and the pinned SDK are documented in [NOTICE](sql-trace/NOTICE.md). Report security issues privately according to [SECURITY.md](SECURITY.md).
