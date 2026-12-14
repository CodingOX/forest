# Changelog

本文件记录 `CodingOX/forest`（fork 自 `dromara/forest` 并持续维护）的所有重要版本变更。
格式遵循 [Keep a Changelog](https://keepachangelog.com/zh-CN/1.1.0/)，版本号遵循 [Semantic Versioning](https://semver.org/lang/zh-CN/)。

> **Maven Central 坐标说明**：`groupId` 为 `io.github.codingox`，Java 包名保持 `com.dtflys.forest.*` 不变，原版 Forest 用户只需替换依赖坐标即可零代码成本迁移。

## [Unreleased]

### Added
- **升级 `maven-surefire-plugin` 至 `3.5.2` 并建立离线单测门禁（#6）**
  - 根 `pom.xml` 升级 `maven-surefire-plugin`（`2.18.1` → `3.5.2`）并显式绑定 `surefire-junit47`，杜绝子模块传递引入 JUnit Platform 时静默执行 0 条 JUnit 4 用例的假绿灯问题；移除 `forest-spring-boot-starter/pom.xml` 中重复锁死的 `2.18.1` 配置。
  - 在 `forest-mock` 新增 `OnlineTest` 分组标记，配合 JUnit 4 `@Category(OnlineTest.class)` 与 `${surefire.excludedGroups}` 自动隔离 Boot 2 / Boot 3 / Solon 中依赖公网的历史测试（`Test0`/`Test1`/`Test2`/`SSLTest`/`SSLTest2`/`TestConverterBeanListener`/`DemoTest`）。
  - 扩展 `.github/workflows/ci.yml` 为 `core-offline-tests` 与 `ecosystem-offline-tests` 双并行 Job，覆盖 `forest-core` 全量离线测试与 `forest-jaxb`/`forest-jakarta-xml`/`forest-reactor`/`forest-spring-boot3-test`/`forest-solon-plugin` 离线套件。
- **新增三套高性价比核心单元测试套件（`forest-core`）**
  - `TestBackendContract`（42 用例，双后端 × 3 JSON 转换器）：覆盖 `204`/`304`/`HEAD` 空响应体、响应头 `charset` 编码优先级、`executeAsStream` 连接池复用、`503` 重试边界、非 2xx 错误体保留与多值响应头。
  - `TestSSEProtocolEdgeCases`（30 用例，双后端 × 3 JSON 转换器）：覆盖 TCP 小分片跨多字节 UTF-8 拆行、心跳注释行穿插、客户端提前 `close()` 释放连接、非 2xx 错误体读取与连接失败回调、自定义线程池 `asyncListen`。
  - `TestConcurrencySafety`（4 用例）：覆盖 `ForestCache` 多线程并发有界 LRU 淘汰与 `expireAfterAccess` 过期重建、`ForestConfiguration` 并发建代理与变量隔离、12 线程 120 次并发请求零串态。

### Fixed
- **修复 `ForestSSE.listen()` 在服务端返回非 2xx（如 401/429/500）时吞错且仍触发 `onOpen` 的缺陷（#10）**
  - 当 `response.isError()` 为 `true` 时，直接将 SSE 状态置为 `CLOSED` 并终止后续 `doOnOpen` 与流解析：已注册 `onError` 时不再重复触发回调；未注册 `onError` 时显式构造并抛出 `ForestNetworkException`（含状态码与响应对象），彻底消除静默吞错。
  - 在 `TestSSEProtocolEdgeCases` 补充双后端 429（`onError` 精确回调 1 次且零 `onOpen`/`onClose`/数据回调）与 401（抛出 `ForestNetworkException`）回归测试。
- **修复全局 `forest.base-address-*` 与接口级 `@Address` 覆盖 `@BaseRequest(baseURL)` 优先级的缺陷（#11）**
  - `ForestMethod#makeRequest` 将全局 `configuration.getBaseAddress()` 与 `configuration.getBaseAddressSource()` 写入低优先级 `baseAddress`（而非高优先级 `address`）。
  - `ForestMethod#processMethodAnnotations` 为接口类级与方法级注解分别写入 `__base__` 标记，使 `AddressLifeCycle#isBaseInterceptor` 真实生效，确立 `方法级 @Address > 接口级 @BaseRequest(baseURL) > 接口级 @Address > 全局 baseAddress` 的完整优先级。
  - `ForestURL#getPort` 仅在请求同时显式声明 `scheme` 与 `host` 时才按协议默认端口短路，修复仅调用 `url.setScheme(...)` 时误将继承自 `baseAddress` 的端口重置为 80/443 的问题，并在 `setBaseAddress` 中触发 URL 重建。
  - 恢复 `forest-spring-boot-test`、`forest-spring-boot3-test` 与 `forest-solon-plugin` 中 `TestAddress` / `TestAddressSource` 全部通过，并移除 CI 中对 `TestAddress` 的临时排除。
- **修复 `TestDownloadClient` 中 `MockResponse.setBody(buffer)` 与 `buffer.readAll()` 共用可变 `Buffer` 引发的偶发 `Read timed out` 竞态，并恢复 `forest-spring-boot-test` 的 `BaseSpringBootTest` 跨类包名清理（#6）**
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
