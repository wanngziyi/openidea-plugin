# OpenIDEA 插件集合

本仓库用于存放各个 OpenIDEA 插件，每个插件使用独立子目录，分别维护源码、构建配置、测试和文档。

## 插件索引

| 目录 | 插件 | 功能 | 开发说明 |
| --- | --- | --- | --- |
| `sql-trace/` | SQL Trace（`aohan.sql-trace`） | 独立 SQL 面板；通过 JDBC Agent 查看 MySQL / PostgreSQL 的 SQL、参数、耗时和异常 | [SQL 插件 README](sql-trace/README.md) |

## 开发入口

构建和测试命令在对应插件目录内执行。SQL 插件示例：

```sh
cd sql-trace
bash scripts/build.sh
```

产物位于 `sql-trace/dist/`，安装方式及测试命令见插件 README。

## 目录约定

- 新插件使用独立子目录，不在总目录放置某个插件专属的源码或构建配置。
- 各插件独立管理依赖和构建产物，目前不引入共享 Cargo / npm workspace。
- `.git/` 保留在总目录，不为子目录创建嵌套仓库。
- 设计文档放在各插件的 `docs/design/<需求目录>/`，用该目录的 `README.md` 建立索引；通过仓库 `.git/info/exclude` 排除，不修改 `.gitignore` 排除设计文档。
