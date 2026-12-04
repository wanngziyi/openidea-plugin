# 第三方组件

本项目使用下列第三方组件；版本和来源用于复现构建，不代表第三方对本插件背书。

| 组件 | 版本 | 许可 | 来源 |
| --- | --- | --- | --- |
| OpenIDEA Rust SDK | v0.1.56 / 745099feaae47dc8a9d00b15ff046d80871ff1de | Apache-2.0 | https://github.com/l0ng-ai/openidea |
| Byte Buddy | 1.15.11 | Apache-2.0 | https://github.com/raphw/byte-buddy |
| Java-WebSocket | 1.5.7 | MIT | https://github.com/TooTallNate/Java-WebSocket |
| Gson | 2.11.0 | Apache-2.0 | https://github.com/google/gson |
| SLF4J | API2.0.6 / NOP2.0.13 | MIT | https://www.slf4j.org |
| serde / serde_json | 见Cargo.lock | MIT / Apache-2.0 | https://github.com/serde-rs |

OpenIDEA SDK的原始许可证随 `vendor/openidea-plugin/LICENSE` 保留。Agent JAR包含依赖原有许可证资源；依赖包的完整许可证可在各自发布包与上游仓库查阅。

TypeScript、esbuild和测试框架仅用于开发构建；数据库驱动与ORM集成fixture不作为本插件运行依赖打包。

没有复制参考 IntelliJ MyBatis Log 插件的实现代码。
