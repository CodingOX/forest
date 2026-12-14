# Changelog

本文件记录 `CodingOX/forest`（fork 自 `dromara/forest` 并持续维护）的所有重要版本变更。
格式遵循 [Keep a Changelog](https://keepachangelog.com/zh-CN/1.1.0/)，版本号遵循 [Semantic Versioning](https://semver.org/lang/zh-CN/)。

> **Maven Central 坐标说明**：`groupId` 为 `io.github.codingox`，Java 包名保持 `com.dtflys.forest.*` 不变，原版 Forest 用户只需替换依赖坐标即可零代码成本迁移。

## [Unreleased]

### Fixed
- **修复文件上传中文文件名乱码，并支持 RFC 5987 `filename*=UTF-8''`（#3，上游 #266 / #252）**
  - 在 `AbstractBodyBuilder` 新增统一的 `buildMultipartContentDisposition()` 与 RFC 5987 编码实现：纯 ASCII 文件名保持原 `filename="..."` 格式完全向后兼容；包含中文等非 ASCII 字符时同时输出 `filename="..."` 与 `filename*=UTF-8''...`，同时兼容传统 UTF-8 服务端与按 ISO-8859-1 / RFC 5987 解析的服务端（如 multer / busboy）。
  - 在 `OkHttp3BodyBuilder`（通过 `Headers.Builder#addUnsafeNonAscii`）与 `HttpclientBodyBuilder`（通过 `FormBodyPartBuilder`）双后端统一接入该逻辑。
  - 修复 `HttpclientBodyBuilder` 在仅上传单文件（无其他普通表单字段）时未设置 `HttpMultipartMode.RFC6532` 与字符集、回退 `STRICT/US-ASCII` 导致中文文件名变 `????` 乱码的问题。
  - 修复 `ForestRequest.addFile(String, File, String, String)` 与 `HttpclientMultipartCommonBody` 构造函数忽略自定义 `filename` 参数的问题。
  - 新增双后端端到端回归测试 `TestChineseFilenameUpload` 并纳入 GitHub Actions CI 门禁。

### Changed
- **从 `forest-core` 移除冗余的 `cn.hutool:hutool-cache` 依赖（#2）**
  - 核查全仓主代码确认已零引用 `cn.hutool.cache.*`，将 `forest-core/pom.xml` 依赖收敛为 `cn.hutool:hutool-core`，以维持 v1.x 公开 API `ForestRequest.executeAsStream(Consumer3)` 的二进制与源码向后兼容。

### Planned
- 其余规划项详见本仓库 GitHub Milestones（`v1.9.0` / `v2.0.0`）。

---

## [1.8.1] - 2026-12-14

### Security
- **修复 `@DownloadFile` 远端 `Content-Disposition` 路径穿越任意文件写入漏洞（CWE-22，上游 #267）**
  - 在 `DownloadLifeCycle` 新增 `resolveSafeTargetFile()` 路径安全校验：拒绝远端文件名中的路径分隔符（`/`、`\`）、`.`、`..` 及空字节 `\0`，并强制校验规范化落盘路径必须严格位于目标下载目录内；拦截时记录异常到 `ForestResponse` 并抛出 `ForestRuntimeException` 阻断写入。
  - 兼容不区分大小写的 `Content-Disposition` `filename=` 参数解析。

### Added
- **新增原始字符串请求体接口 `ForestRequest.addRawBody(String)`（上游 #249 / PR #263）**
  - 直接封装 `ConstantVariable` 跳过模板变量解析，解决编程式接口发送空 JSON `{}` 或含 `${...}` 字面量时误触发占位符语法错误的问题。
- **新增 GitHub Actions CI 与 Maven Central 自动发版流水线**
  - 新增 `.github/workflows/release.yml`：推送 `v*` Tag 或手动触发时自动完成 JDK 17 编译、GPG 签名、发布至 Sonatype Central Portal 并创建 GitHub Release。
  - 新增 `.github/workflows/ci.yml`：对 `master` 分支的 Push/PR 自动运行核心离线回归测试。

### Fixed
- **修复 Spring Boot 启动 `BeanPostProcessorChecker` 自动代理警告（上游 #247 / #257）**
  - 将 `forest-spring-boot-starter` 与 `forest-spring-boot3-starter` 中的 `ForestAutoConfiguration#forestBeanRegister` 和 `forestBeanProcessor` 声明为 `static`，并将 `ForestBeanRegister` 改为实现 `BeanDefinitionRegistryPostProcessor`。
  - 在 `postProcessBeanDefinitionRegistry` 中通过 Spring Boot 官方 `Binder` 显式绑定 `forest.*` 配置，修复提前注册导致的 `application.yml`（如 `forest.bean-id`）绑定失效问题。
- **修复高并发/异步调用偶发 `urlTemplate is null` 空指针异常（上游 #248）**
  - 使用 JDK 原生 `ReentrantLock`（避免 JDK 21 虚拟线程 Pinning）+ 有界访问顺序 `LinkedHashMap` 重写 `ForestCache`，替换 Hutool `LRUCache`，消除高并发淘汰竞态返回 `null` 的问题，并在 `MappingURLTemplate.get()` 增加非空兜底。
- **补齐 HTTP 307 / 308 重定向支持（上游 #236）**
  - 在 `HttpStatus` 新增 `PERMANENT_REDIRECT = 308`，扩展 `ForestResponse.isRedirection()` 支持 308 并保持 307/308 原 HTTP 方法与请求体不变；同时在 `ResponseHandler` 为无 `Location` 头的 3xx 响应补充判空防护。
- **修复 URL Query 参数值中 `+` 未编码导致服务端解码为空格的问题（上游 #230 / PR #265）**
  - 从 `URLEncoder` 查询参数免编码白名单中移除 `'+'`，确保 `+` 正确编码为 `%2B`。
- **修复新版 Maven 3.9+/3.10 下 5 个子模块重复声明 `fastjson` 依赖及 2 处废弃 `${parent.version}` 导致的构建失败**。

### Changed
- **Maven Central 发布坐标与插件升级**
  - 全仓 `groupId` 统一迁移至 `io.github.codingox`，清理已停服的 `oss.sonatype.org` 配置。
  - 升级 `central-publishing-maven-plugin` 至 `0.12.0`、`maven-gpg-plugin` 至 `3.2.7`、`maven-javadoc-plugin` 至 `3.11.2`（修复 JDK 17 下 `<doclint>none</doclint>` 校验），非发布模块统一通过 `maven.deploy.skip=true` 自动跳过发布。
  - `maven-surefire-plugin` 的 `skipTests` 改为属性化 `${skipTests}`（支持命令行 `-DskipTests=false` 按需执行单测），补全 `.gitignore` 忽略嵌套 `**/target/` 与 `**/.flattened-pom.xml`。

---

## [1.8.0] - 2025-10-10

- Fork 基线版本（同步自 `dromara/forest` commit `52d68e97`）。
