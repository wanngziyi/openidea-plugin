# 官方 SDK 来源

- 上游：`https://github.com/l0ng-ai/openidea`
- tag：`v0.1.56`
- commit：`745099feaae47dc8a9d00b15ff046d80871ff1de`
- 原路径：`sdk/rust/openidea-plugin`
- WIT：`openidea:plugin@1.19.0`
- 许可：Apache-2.0，原文见本目录 `LICENSE`

`Cargo.toml`、`src/`、`wit/`保持该提交原样。Git依赖下载受到本机网络和IDE自动Cargo元数据查询影响，故只固定这份约704KiB的官方SDK源码，不复制整个IDE。

升级SDK必须同时更新来源、对比原文件并重新执行插件宿主测试。不得在这里修改SDK来迁就插件逻辑。
