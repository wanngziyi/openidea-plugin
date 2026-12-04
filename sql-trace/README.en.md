# SQL Trace for OpenIDEA

[简体中文](README.md) | English

SQL Trace is a runtime SQL tracing plugin for OpenIDEA. A Java Agent captures SQL templates, bound parameters, duration, errors, and batch information at the JDBC driver boundary and displays them in a dedicated tool window without enabling framework DEBUG logs.

- Plugin ID: `aohan.sql-trace`
- Current version: `0.1.0`
- OpenIDEA plugin API: `^1.19`
- License: Apache-2.0

## Features

- Inspect SQL templates, bound parameters, duration, outcome, and errors.
- Display parameter-substituted SQL while preserving the original template as the authoritative view.
- Expand batch execution by parameter group.
- Explicitly mark missing parameters, truncation, streams/LOBs, unknown types, and partial SQL reconstruction.
- Filter executions by session, database, outcome, and text.
- Local-only communication: no SQL upload, no business database connection, and no SQL execution.
- Automatically load the Agent for local Java Run/Debug launches; SQL parameters are transferred only after the user confirms a session connection.

## Support matrix

| Area | Support |
| --- | --- |
| OpenIDEA | 0.1.57, plugin API 1.19 |
| Databases | MySQL Connector/J and PostgreSQL JDBC |
| Frameworks | MyBatis, MyBatis-Plus, tk.mybatis, MyBatis-Flex, Hibernate, JdbcTemplate, and plain JDBC |
| Java | JDK 8, 11, 17, and 21 |
| Launch modes | Local Application, Spring Boot, and JAR Application Run/Debug inside OpenIDEA |
| Build tooling | Maven; Gradle integration is not part of the first release |
| Remote execution | Automatic injection is not supported for remote hosts, containers, or external terminals |

Framework support is provided at the JDBC driver boundary and does not depend on framework logs or a MyBatis plugin. Integration tests cover only the documented database driver and framework combinations.

## How it works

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

The Agent installs driver-level probes during application startup and publishes an owner-only session descriptor. After the user confirms a connection, OpenIDEA subscribes to SQL events over a random loopback port. SQL parameters are not sent to the panel before that confirmation.

## Installation and usage

### OpenIDEA Marketplace

The initial Marketplace registration has been merged and the official index is being published. Once available, install it from **Settings → Plugins → Marketplace**.

### Local package

Download `aohan.sql-trace-<version>.oiplugin` from a GitHub Release, then use **Install from plugin package file** in OpenIDEA.

### 1. Grant permissions

Enable SQL Trace in **Settings → Plugins** and confirm these permissions:

| Permission | Purpose |
| --- | --- |
| `java.agent` | Loads the JDBC observer into local Java Run/Debug launches |
| `project.read` | Shows only SQL sessions belonging to the current project |
| `events` | Watches session files and WebSocket readiness events |
| `net:127.0.0.1` | Connects to the local session only; no external network access |
| `fs.read:~/.openidea-sql-trace/sessions` | Reads the plugin's owner-only local session descriptors |
| `clipboard` (optional) | Writes to the clipboard only after an explicit Copy action |

### 2. Start the application

After enabling the plugin and granting `java.agent`, use the normal **Run** or **Debug** action for a local Java / Spring Boot / JAR Application configuration. An already-running JVM must be restarted before the Agent can load.

The launch console should contain:

```text
SQL_TRACE_AGENT_READY protocol=1
```

### 3. Connect the session

Open the **SQL Trace** tool window, select the application session, and confirm the connection. JDBC calls are captured only after confirmation.

### 4. Inspect SQL

Selecting an execution exposes:

- SQL: readable, parameter-substituted output;
- Template: the SQL template received by JDBC;
- Parameters: setter, type, value, and capture warnings;
- Error: the execution exception;
- Batch: parameter groups and their results.

## Maven applications and tests

Normal IDE Run/Debug launches load the Agent automatically. Explicit integration is still required for:

- Spring Boot Maven goals: add the packaged `agent/sql-agent.jar` through `spring-boot.run.agents`;
- Surefire/Failsafe: append `-javaagent:<absolute JAR path>` to the forked test JVM's `argLine`;
- custom Maven profiles: preserve existing agents, JaCoCo, debug options, and JVM arguments.

`MAVEN_OPTS` alone does not add the Agent to application or test child JVMs, and `forkCount=0` does not create a child JVM. SQL Trace does not modify business `pom.xml` files, DataSources, or logging levels.

## Build

Requirements:

- Rust with the `wasm32-wasip2` target;
- a JDK;
- Maven;
- Node.js.

From the `sql-trace/` directory:

```sh
rustup target add wasm32-wasip2
bash scripts/build.sh
```

Generated artifacts:

```text
dist/plugin.wasm
agent/sql-agent.jar
web/
dist/aohan.sql-trace-0.1.0.oiplugin
```

The OpenIDEA SDK is pinned under `vendor/openidea-plugin/`; its source and revision are recorded in `vendor/openidea-plugin/UPSTREAM.md`.

## Tests

Basic regression:

```sh
cargo test --locked --lib
mvn -B -ntp -f sql-agent/pom.xml test
npm run typecheck
npm test
node scripts/test-discovery.mjs
```

The full framework and database matrix requires isolated MySQL and PostgreSQL environments:

```sh
mvn -B -ntp -f integration-tests/pom.xml install -DskipTests
node scripts/test-matrix.mjs
node scripts/test-launchers.mjs
node scripts/test-transport.mjs
node scripts/test-wire.mjs
node scripts/test-jdk.mjs
node scripts/test-performance.mjs
```

The isolated fixtures use `sql_trace_it`, `sql_trace_test`, and `sql_trace_probe`. Real database matrices, performance tests, and native UI acceptance must be run separately; unit tests and synthetic events are not substitutes.

## Security and privacy

- Uses a `127.0.0.1` loopback WebSocket only and never uploads SQL or parameters.
- Session descriptors live in `~/.openidea-sql-trace/sessions` with owner-only permissions.
- Authentication tokens are not written to logs or exposed to the web panel.
- SQL parameters may contain sensitive business data; the user is warned before connecting.
- History is memory-only and capped at 2,000 executions or 16 MiB; reloading the plugin clears it.
- Results are not read, SQL is not executed, and transactions are not committed automatically.
- A successful JDBC call does not prove that the transaction committed.

## SQL reconstruction limits

Displayed SQL is reconstructed from JDBC templates and bound parameters. It is not the database wire-protocol text and is not guaranteed to be replayable.

- Streams, LOBs, unknown types, missing parameters, and truncated values are marked as partial reconstruction.
- Streams and LOBs are never read solely for display, and setters are never replayed.
- `setObject` values are shown in full only when the target type is known not to change the binding; unverified conversions retain the original call and a warning.
- Truncated direct SQL and batch entries remain explicitly marked.

## Limitations

- The first release supports MySQL and PostgreSQL drivers only.
- Gradle, remote projects, containers, and external terminals are outside automatic injection.
- Result sets are not captured.
- Transaction commit status is not reported.
- Reloading the plugin clears in-memory history.

## Layout

```text
src/                 Rust / WASM plugin host
web-src/             Web panel source
sql-agent/           Java JDBC Agent
integration-tests/   Database and framework fixtures
scripts/             Build, packaging, and test scripts
vendor/              Pinned OpenIDEA Rust SDK
plugin.toml          OpenIDEA manifest
```

## License

[Apache License 2.0](LICENSE). See [NOTICE.md](NOTICE.md) for third-party components.
