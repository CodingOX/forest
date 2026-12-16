# Changelog

本文件记录 `CodingOX/forest`（fork 自 `dromara/forest` 并持续维护）的所有重要版本变更。
格式遵循 [Keep a Changelog](https://keepachangelog.com/zh-CN/1.1.0/)，版本号遵循 [Semantic Versioning](https://semver.org/lang/zh-CN/)。

> **Maven Central 坐标说明**：`groupId` 为 `io.github.codingox`，Java 包名保持 `com.dtflys.forest.*` 不变，原版 Forest 用户只需替换依赖坐标即可零代码成本迁移。

## [Unreleased]

### Planned
- 后续规划项详见本仓库 GitHub Milestones（`v2.0.0`：Spring Boot 4 Starter `#7`、JDK 17/21 原生 `java.net.http.HttpClient` 后端 `#8`）。

---

## [1.9.0] - 2026-12-16

### Breaking / Compatibility Notes
- **OkHttp 最低版本基线由 `3.x` 提升至 `4.x`（推荐 `4.12.1`）**：`OkHttp3BodyBuilder` / `OkHttpStreamingBody` / `OkHttp3Executor` 已全面迁移至 OkHttp 4 API。若下游工程使用 **Spring Boot ≤ 2.6** 或自行锁定 `okhttp:3.x`（如 `3.14.9`），使用 `okhttp3` 后端将在运行期抛出 `NoSuchMethodError`；请升级至 **Spring Boot 2.7+ / OkHttp 4.x+**，或在 `forest.backend=httpclient` 下排除 `okhttp` 依赖。
- **Spring Boot 2.7 下游安全提示**：由于 Maven 3 不会向下游传递依赖包自身的 `<dependencyManagement>`，继承 `spring-boot-starter-parent:2.7.x` 或导入 `spring-boot-dependencies:2.7.x` BOM 的项目默认会解析到 `okhttp:4.9.3`（携带 `okio:2.8.0`，含 CVE-2023-3635）与 `kotlin:1.6.21`。`forest-core` 运行期兼容 `4.9.3–4.12.x`，但**建议 Boot 2.7 业务根 POM 显式覆盖 `<okhttp.version>4.12.1</okhttp.version>`（及 `<kotlin.version>1.9.25</kotlin.version>`）**以消除 `okio` CVE。

### Security
- **升级底层 OkHttp 引擎至 `4.12.1` 并现代化构建插件，同时沉淀 Apache HttpClient 5 架构决策记录（#1，ADR-0001）**
  - 将 `forest-core` 依赖的 OkHttp 升级至 `4.12.1`（自动携带无 CVE-2023-3635 的 `okio:3.6.0`，对齐 `kotlin-bom:1.9.25`），消除历史 CVE 与证书兼容性问题；清理 `HttpclientMultipartFileBody` 残留的 `okio` 未使用引用，并在 `forest-core` 保持不直连 `okio` 以便纯 Java 排除 `okhttp` 后零 `okio`/`kotlin` 残留。
  - 在 `docs/adr/0001-apache-httpclient5-strategy.md` 记录 v1.9.0 保留 Apache HttpClient `4.5.14` 公开 API 兼容、v2.0.0 优先落地 JDK 原生 `java.net.http.HttpClient`（#8）并按需以独立 SPI 模块提供 HC5 的架构决策。
  - 升级 Maven 构建插件（`maven-compiler-plugin:3.14.1`、`maven-jar-plugin:3.4.2`、`maven-source-plugin:3.3.1`、`maven-deploy-plugin:3.1.4`、`flatten-maven-plugin:1.6.0`）并对齐 `example-chatgpt` 的 `fastjson` 至 `1.2.84`。
- **兼容范围内升级安全依赖、修复已知 CVE 与根 POM/BOM 传递污染（#9）**
  - **解除根 POM 的 Spring Boot 2.7 BOM 全局污染**：移除根 `pom.xml` 对 `spring-boot-dependencies:2.7.18` 的全局导入，由 `forest-spring-boot-starter` 与 `forest-spring-boot3-starter` 各自导入对应版本 BOM（Boot 3 升级至 `3.5.16`，告别已 EOL 的 `3.1.4`），彻底消除下游模块被反向降级 `json-path` 至 `2.7.0`（CVE-2023-51074）及 `forest-spring-boot3-starter` 混入 Boot 2.7 / Spring 5.3 / `snakeyaml:1.30` 的缺陷。
  - **运行时传递依赖安全升级（全量保持 JDK 8 与 v1.x 向后兼容）**：`json-path` `2.9.0 → 2.10.0`（自带 `json-smart:2.6.0`，消除高危 CVE-2024-57699）、`httpclient`/`httpcore` 对齐至 4.x 最终版 `4.5.14`/`4.4.16`、`commons-io` `2.18.0 → 2.22.0`、`hutool-core` `5.8.35 → 5.8.48`、`protobuf-java` `3.25.5 → 3.25.9`、`slf4j-api` `2.0.16 → 2.0.20`；Boot 2 Starter 锁定 `snakeyaml:1.33`。
  - **清理 Starter 与根 POM 传递污染及隐式依赖泄漏**：移除 `forest-spring-boot3-starter` 未使用的 `caffeine:3.1.8`；为两版 Starter 的 `spring-boot-configuration-processor` 补齐 `<optional>true</optional>`；将根 POM 的 `mockserver-netty` 与 `xercesImpl` 收敛至 `test` scope，并同步修复此前被隐式遮蔽的 4 处源码问题（`MappingURLTemplate` 改用 JDK 原生 `ThreadLocalRandom` 替代未声明的 `commons-lang3`、`ForestConvertException` 修复误导包 `org.joda.time.convert.Converter` 为 `ForestConverter`、`HttpclientForestResponse` 删除未用 `javax.mail` 导入、`forest-core` 显式声明 `javax.servlet-api:provided` 与 `kotlinx-coroutines-core:1.8.1`）。
  - **可选/编译期/测试期依赖 CVE 治理**：`fastjson` `1.2.83 → 1.2.84`（CVE-2026-16723）、`fastjson2` `2.0.53 → 2.0.66`（同步修复 `ForestFastjson2Converter.convertObjectToMap` 在 `fastjson2 2.0.6x` 下误将 POJO 中的 `Lazy` Lambda 转为循环 `JSONObject` 的兼容性问题）、`jackson` `2.18.2 → 2.18.13`（17 项漏洞）、`spring-framework` `5.3.20 → 5.3.39`、`commons-fileupload` `1.5 → 1.6.0`（CVE-2025-48976）、`commons-lang3` `3.9 → 3.22.0`（CVE-2025-48924）、`netty-all` `4.1.115.Final → 4.1.142.Final`（25 项漏洞）、`logback` `1.5.15 → 1.5.38`、`log4j` `2.17.1 → 2.25.6`。
- **加强 `ForestResponse.getFilename()` 路径穿越纵深防御（#20，上游 PR #268）**
  - `ForestResponse.getFilename()` 对来自 `Content-Disposition` 的远端文件名自动剥离目录前缀（`/`、`\`）并过滤空串、`.`、`..` 及空字节 `\0`，降低业务直接读取文件名落盘的路径穿越风险；同时新增 `getRawFilename()` 供 `DownloadLifeCycle` 维持 `@DownloadFile` 的严格拒绝抛错契约。

### Added
- **支持异步请求自动透传 SLF4J MDC 上下文（#4，上游 #235）**
  - 新增 `MdcContextUtils`（首次 `LinkageError` 熔断降级），在 `AsyncHttpExecutor`、`KotlinCoroutineHttpExecutor`、`ForestSSE.asyncListen`、`ForestFuture.toCompletableFuture` 与 `MethodLifeCycleHandler` 异步路径捕获提交线程的 SLF4J MDC 上下文并在执行线程恢复与清理（兼顾线程池复用、无 SLF4J 依赖降级与 `CallerRunsPolicy` 同步回退）。
  - 同步将 `ForestURL` 由直接静态引用 `org.slf4j.LoggerFactory` 切换为 `ForestLogger`（新增向后兼容的 `default warn(...)`），确保无 SLF4J 类路径环境下端到端平滑降级至 JDK 日志；并修复 `KotlinCoroutineHttpExecutor` DCL 锁对象与异常路径未在 `finally` 归还 channel 名额导致挂起的问题。
- **新增 OAuth2 `TokenAt.HEADER_NO_PREFIX` 与 IPv6 字面量 URL 完整支持（#5，上游 #261 / PR #262 / #256）**
  - 支持将 OAuth2 Token 无前缀直接写入 `Authorization` 或自定义请求头；`URLUtils`、`MappingURLTemplate` 与 `ForestURL` 完整支持 `[::1]` / `[2001:db8::1]:8080` 等 IPv6 字面量地址解析与序列化，统一规范化 `host` 为 `[::1]` 共享路由，并拒绝未闭合方括号、安全降级无协议非法端口。
- **升级 `maven-surefire-plugin` 至 `3.5.2` 并建立离线单测门禁（#6）**
  - 根 `pom.xml` 升级 `maven-surefire-plugin`（`2.18.1` → `3.5.2`）并显式绑定 `surefire-junit47`，杜绝子模块传递引入 JUnit Platform 时静默执行 0 条 JUnit 4 用例的假绿灯问题；移除 `forest-spring-boot-starter/pom.xml` 中重复锁死的 `2.18.1` 配置。
  - 在 `forest-mock` 新增 `OnlineTest` 分组标记，配合 JUnit 4 `@Category(OnlineTest.class)` 与 `${surefire.excludedGroups}` 自动隔离 Boot 2 / Boot 3 / Solon 中依赖公网的历史测试（`Test0`/`Test1`/`Test2`/`SSLTest`/`SSLTest2`/`TestConverterBeanListener`/`DemoTest`）。
  - 扩展 `.github/workflows/ci.yml` 为 `core-offline-tests` 与 `ecosystem-offline-tests` 双并行 Job，覆盖 `forest-core` 全量离线测试与 `forest-jaxb`/`forest-jakarta-xml`/`forest-reactor`/`forest-spring`/`forest-spring-boot-test`/`forest-spring-boot3-test`/`forest-solon-plugin` 离线套件。
- **新增高性价比核心单元测试套件（`forest-core` / `forest-spring` / `forest-spring-boot3-test`）**
  - `TestBackendContract`（42 用例）、`TestSSEProtocolEdgeCases`（30 用例）、`TestConcurrencySafety`（4 用例）、`TestOkHttp4Compatibility`、`TestIssue5Fixes`、`TestAsyncMdcPropagation`、`TestRelease190UpstreamFixes`、`ClientFactoryBeanRoleTest`、`TestForestScannerRegisterIsolation`。
- **支持 `Interceptor#getOrder()` 向后兼容默认排序与快照安全遍历（#36，上游 #ID76U8 / #I673RM）**
  - `Interceptor` 新增 `default int getOrder()`，全局 / 基类 / 方法级与拦截器链按 `@Order` / `getOrder()` 稳定排序，内部改用快照遍历保障并发修改安全。
- **支持 `@HTTPProxy(enabled)` 动态开关与 `@OAuth2` 复用业务配置和代理（#37，上游 #I57HTQ / #I8QP56）**
  - `@HTTPProxy` 支持基于模板渲染的 `enabled` 条件启停；`@OAuth2` 复用当前业务请求的 `ForestConfiguration`、相对 `tokenUri` 与代理（新增 `inheritProxy` 选项），并增加同步重入保护。
- **支持 Spring Boot `forest.enabled` / `forest.scan-enabled` 开关、`ForestConfigurationCustomizer` 扩展点与多 JSON 实现冲突告警（#38，上游 #ID2QAI / #I7XA84 / #ICYE4I）**
  - Boot 2 / Boot 3 自动装配新增 `forest.enabled` 与 `forest.scan-enabled`（`@ForestScan` 同步感知 `forest.enabled=false`）；新增 `@FunctionalInterface ForestConfigurationCustomizer` 与双锚点按 `@Order` 回调监听器；`JSONConverterSelector` 在默认探测命中多个 JSON 库并实际使用时输出一次性 `WARN`。
- **扩展 `ForestCookieStorage` 请求级默认重载支持多租户 Cookie 隔离（#39，上游 #ICVRS2）**
  - 新增 `load(ForestRequest, ForestURL, ForestCookies)`、`load(ForestRequest, ForestURL)` 与 `save(ForestRequest, ForestCookies)` 默认方法并保留 `ForestCookies.strict(false)` 状态，`MethodLifeCycleHandler` 统一透传 `ForestRequest`。

### Fixed
- **修复 OkHttp 后端以流式 `@DataFile` 上传大文件引发 OOM 的缺陷（#19，上游 Gitee #ID5HFP）**
  - 新增 `OkHttpStreamingBody`（8KB 分块写入并标记 `isOneShot()`、在 `finally` 安全关闭输入流），替代 `OkHttp3BodyBuilder.createFileBody` 中一次性 `multipart.getBytes()` 加载整文件的做法。
- **修复 3 个转换器忽略 `charset` 参数导致非 UTF-8 平台（如 Windows GBK）乱码（#19，上游 Gitee #IDPCOM / !113）**
  - `DefaultAutoConverter` 新增 `charset` 感知转换重载并在 `readAsString` / `bytesToString` / `inputStreamToString` / `fileToString` 严格传递编码（默认 UTF-8）；`DefaultBinaryConverter` 不再硬编码 UTF-8 或平台默认编码；`ForestJacksonConverter.convertToJavaObject(InputStream, ..., Charset)` 改用带显式字符集的 `InputStreamReader` 解码。
- **修复 `OkHttp3BodyBuilder` 3 处请求体边界缺陷与 `HttpclientBodyBuilder` 丢失 `boundary` 问题（#19，上游 Gitee #IDFNEV / !132 / !112）**
  - 修正 `OkHttp3BodyBuilder.setStringBody` 将 `isNotBlank(rawContentType)` 误写为 `isBlank` 的缺陷；补齐 `addMultipart` 与 `setBinaryBody` 对非法 `Content-Type` 的显式异常校验并移除无界静态 `MEDIA_TYPE_CACHE`；修正空 multipart 占位 MIME 类型拼写错误（`"text/pain"` → `"text/plain"`）。
  - 修复 `HttpclientBodyBuilder.setFileBody` 在用户显式声明 `multipart/form-data` Content-Type 时未生成并回写 `boundary` 的缺陷。
- **修复 `AsyncHttpExecutor` 异步线程池未捕获异常静默丢失，并统一双后端同步异常透传行为（#20，上游 Gitee !108 / `b1f1d6b0`）**
  - `AsyncHttpExecutor.execute` 补充 `future.exceptionally(...)` 兜底，在底层同步执行器尚未产出响应时恢复 MDC 上下文并将异常转交 `lifeCycleHandler.handleSyncWithException(...)`（同时防止已处理异常重复回调 `onError`）。
  - 移除 `SyncHttpclientRequestSender` 对自定义非 `ForestRuntimeException` 的多余二次包装，使 HttpClient 与 OkHttp3 后端的异常类型完全一致。
- **修复 `ForestURL.setScheme` 未刷新 `ssl` 标记、Elvis 表达式误判空与 JSONPath 空值 NPE（#20，上游 Gitee !109 / #IJN74H / #IDPICX）**
  - `ForestURL.setScheme` 与 `setAddress` 同步刷新 `ssl` 标记与 URL 缓存（`https` 不再误用 80 端口，且大小写不敏感）。
  - `MappingElvisExpr.render` 改用 `obj == MappingValue.EMPTY` 替代 `obj instanceof MappingValue`，修复 `@Var` 非全局变量恒回退默认值的问题。
  - `ResultGetter.getByPath` 捕获 `PathNotFoundException` 并对 `null` 节点安全返回 `null`，避免 NPE。
- **修复高并发 `ForestDynamicURL` 竞态、`ForestProxy` 缓存串号与 `SocksAuthenticator` 空密码 NPE（#20，上游 Gitee #IKBEIY / GitHub #170）**
  - `ForestDynamicURL.checkAndRefreshURL()` 改用 `ReentrantLock` 先在局部对象完成模板渲染再安全发布给 `volatile renderedURL`，消除高并发读取到半初始化对象导致 `host` 丢失退化为 `localhost` 的竞态。
  - `ForestProxy.cacheKey()` 纳入 `type`、`username`、`password` 与 `charset`，防止同 `host:port` 不同协议或账号的代理串用缓存客户端；修复 `SocksAuthenticator` 使用 `Optional.of(password)` 在空密码时抛出 NPE 的问题。
- **修复 `URLEncoder` 非 ASCII 数字误判、日志配置与裸栈输出、OkHttp 响应 `boundary` 丢失及 `BasicAuth` 空密码问题（#19 / #20，上游 Gitee #IKREI6 / !133 / #IJU9G5 / #ID6FBJ / GitHub #122 / #151）**
  - `URLEncoder.isHexCharacter` 收紧为 ASCII `'0'..'9'`，修复 `%１２` / `%١٢` 等非 ASCII 数字前百分号漏编码问题。
  - `BaseLogEnabledLifeCycle` 补齐接口级 `@LogEnabled` 的 `logRequestHeaders`、`logRequestBody`、`logResponseHeaders` 属性复制；移除 `MethodLifeCycleHandler` 绕过 `log-enabled=false` 的裸 `th.printStackTrace()`。
  - `OkHttp3ForestResponse` 使用完整 `mediaType.toString()` 构造 `ContentType`，保留 `boundary` 等响应参数；`BasicAuth` 对 `null` 密码按空串 `""` 处理，避免拼接出 `"username:null"`。
- **完善 Spring `ClientFactoryBean` 基础设施角色与多上下文扫描隔离（#21，上游 Gitee #IJU8UT / #IK8552 规避）**
  - `ClientFactoryBeanUtils` 为代理 `FactoryBean` 标记 `BeanDefinition.ROLE_INFRASTRUCTURE`；新增 `ForestConfiguration.createNewConfiguration(id)` 并在 Boot 2 / Boot 3 `ForestBeanRegister` 中使用，保证同 JVM 多上下文配置独立。
  - Boot 2 / Boot 3 `ForestScannerRegister` 改为按 `BeanDefinitionRegistry` 隔离扫描配置，同上下文内多个 `@ForestScan` 累加且不被官方 `ForestAutoConfiguration` 的默认包覆盖，同时保留静态访问方法维持 v1.x 向后兼容。
- **修复 Cookie 解析/多值透传与 `ContentType` 多参数解析缺陷（#5，上游 #245 / #254）**
  - 完善 `ForestCookie` 属性解析（按 RFC 6265 将 `Max-Age <= 0` 与过期 `Expires` 设为 `Duration.ZERO` 立即过期）与 `ForestHeaderMap` 合并/清理（`clear()` 同步重置 `cookieHeader`）；`ForestCookies.parse` 仅在具备明确 `Set-Cookie` 特征时剥离首段后保留属性（保留常规 `path=`/`version=` 等合法 Cookie）并单条跳过非法名；修复 `ContentType` 构造器仅读取首个分号参数导致后续 `charset` 与子类型丢失，且非法 `charset` 安全回退至 `defaultCharset`。
- **修复 `ForestSSE.listen()` 在服务端返回非 2xx（如 401/429/500、最终 304 / 未跟随 302）时吞错、误入 `onOpen` 与错误流未释放的缺陷（#10）**
  - 在未配置请求级/全局 `successWhen` 时前置注入 SSE 默认成功条件（接受 2xx 与可跟随的 3xx 重定向，排除 304），使生命周期回调与监听入口保持单一真源，彻底避免最终 304 / 未跟随 302 先触发 `onSuccess` 再触发 `onError`；正常 `302 -> 200` 重定向（含重试配置）与自定义 `successWhen` 保持完全兼容。
  - 禁止 `MethodLifeCycleHandler` 在流式/SSE 错误分支提前调用 `response.getResult()` 全量消费错误流；新增 `ForestResponse.bufferBytesUpTo(1 MiB)`（HttpClient / OkHttp3 双后端均支持定长与 chunked 有界读取，超限直接中止关闭不排空），确保未注册 `onError` 时既保留常规错误体可读又不 OOM/不阻塞，并及时释放底层连接。
  - 在 `TestSSEProtocolEdgeCases` 补充独立单连接池（含 OkHttp3 `ConnectionPool` 零活跃泄漏断言）、超限固定/chunked 错误体、429/401/304/302 零 `onSuccess`、重定向与自定义 `successWhen` 回归测试（48 用例）。
- **修复全局 `forest.base-address-*` 与接口级 `@Address` 覆盖 `@BaseRequest(baseURL)` 优先级的缺陷（#11）**
  - `ForestMethod#makeRequest` 将全局 `configuration.getBaseAddress()` 与 `configuration.getBaseAddressSource()` 写入低优先级 `baseAddress`（而非高优先级 `address`）。
  - `ForestMethod#processMethodAnnotations` 为接口类级与方法级注解分别写入 `__base__` 标记，使 `AddressLifeCycle#isBaseInterceptor` 真实生效，确立 `方法级 @Address > 接口级 @BaseRequest(baseURL) > 接口级 @Address > 全局 baseAddress` 的完整优先级。
  - `ForestURL#getPort` 仅在请求同时显式声明 `scheme` 与 `host` 时才按协议默认端口短路，修复仅调用 `url.setScheme(...)` 时误将继承自 `baseAddress` 的端口重置为 80/443 的问题，并在 `setBaseAddress` 中触发 URL 重建；同步修复 `ForestURL#normalizeBasePath()` 与 `ForestURL/ForestDynamicURL#getUserInfo()` 对 `baseAddress` 的回退读取、完整 URL / `@BaseRequest(baseURL)` 覆盖 `baseAddress` 时的路径与用户信息隔离，以及 `ForestDynamicURL` 方法级 `@Address` 覆盖 `host` 时不向新主机泄露模板旧 `userInfo` 凭据。
  - 恢复 `forest-spring-boot-test`（含 `TestBinding`）、`forest-spring-boot3-test` 与 `forest-solon-plugin` 中 `TestAddress` / `TestAddressSource` 全部通过，并移除 CI 中对 `TestAddress` 的临时排除。
- **修复 `ForestResponse.redirectionRequest()` 在 3xx 响应缺少 `Location` 头时提前关闭流的问题**
  - 先校验存在有效 `Location` 再进入重定向移交与 `close()`，避免无 `Location` 的 307/308 退回普通流式响应时无法读取，并在双后端补充字符串与流式回归测试。
- **收紧 `ForestFastjson2Converter`（及 `ForestJacksonConverter`）提取 `Lazy` 属性的反射范围**
  - 仅扫描非静态 `public` 无参 getter，先校验属性存在于序列化结果且未被 `ConvertOptions` 排除再调用，并兼容 `@JSONField(name / serialize)` 别名与忽略配置。
- **修复 `TestDownloadClient` 可变 `Buffer` 竞态、`ErrorTest` 全局 10ms 超时污染与异步测试无界 `latch.await()` 挂死，并完善 Spring Boot 2/3 跨测试类 `ForestScannerRegister` 扫描包隔离（#6）**
- **修复文件上传中文文件名乱码，并支持 RFC 5987 `filename*=UTF-8''` 双写兼容扩展（#3，上游 #266 / #252）**
  - 在 `AbstractBodyBuilder` 新增统一的 `buildMultipartContentDisposition()` 与 RFC 5987 编码实现：纯 ASCII 文件名保持原 `filename="..."` 格式完全向后兼容；包含中文等非 ASCII 字符时同时输出 UTF-8 `filename="..."` 与 RFC 5987 `filename*=UTF-8''...`（作为面向传统 UTF-8 服务端与 ISO-8859-1 / RFC 5987 解析器如 multer / busboy 的工程兼容扩展，而非宣称 RFC 7578 要求）。
  - 在 `OkHttp3BodyBuilder`（通过 `Headers.Builder#addUnsafeNonAscii`）与 `HttpclientBodyBuilder`（通过 `FormBodyPartBuilder`）双后端统一接入该逻辑。
  - 修复 `HttpclientBodyBuilder` 在仅上传单文件（无其他普通表单字段）时未设置 `HttpMultipartMode.RFC6532` 与字符集、回退 `STRICT/US-ASCII` 导致中文文件名变 `????` 乱码的问题。
  - 修复 `ForestRequest.addFile(String, File, String, String)` 与 `HttpclientMultipartCommonBody` 构造函数忽略自定义 `filename` 参数的问题。
  - 新增双后端端到端回归测试 `TestChineseFilenameUpload` 并纳入 GitHub Actions CI 门禁。
- **修复异常处理与泛型反序列化链路（#23）**：消除 `MethodLifeCycleHandler` 错误分支吞没主异常、补齐 `ForestResponse<T>` 泛型擦除恢复（`getResultOpt`）、反序列化异常静默回退 `String` 及异步 `OnError` 未捕获异常丢失。
- **修复 `@DownloadFile` 在 HttpClient 后端的内存全量缓冲 OOM 缺陷（#24）**：改为流式消费响应实体，避免大文件下载触发堆溢出。
- **修复 `FixedRequestPool` 并发计数泄漏与 HttpClient 重试死锁（#25）**：确保异常/取消路径成对调用 `finish()`、清理中断等待节点、修复 `ForestCache` 整秒 `Duration` TTL 计算错误。
- **修复 `@DecompressGzip` 双后端条件反转与非 `String` 解压缺失（#26）**。
- **修复重定向 Cookie 丢失与 `ForestProxy` 自定义 Header 问题（#27）**：为 `ForestCookieHeader` 补齐 `clone()`，修复代理隧道注入与空用户名 NPE。
- **修复 HttpClient `SocketConfig.soTimeout` 缺失导致 TLS/代理握手无限阻塞、`ForestRequest.clone()` 漏拷超时及 OkHttp3 `timeout=-1` 崩溃（#28）**。
- **修复 `List<MultipartFile>` 上传 NPE、Multipart `boundary`/空表单残留边界、二进制直传缺 `OnProgress` 及 OkHttp `form-data` 日志缺失（#29）**。
- **修复组合注解 `@BaseRequest` / `@BaseLifeCycle` 元注解递归失效、`@OverrideAttribute` 映射与 `ReflectUtils` 反射开销（#30）**。
- **修复 `ContentType.isStream()` 误判 `application/stream+json`、参数解析崩溃、`DefaultAutoConverter` 对 `Object.class` JSON 跳过及隐藏死循环（#31）**。
- **修复 XML/Text 编码器破坏 `BinaryRequestBody`（`byte[]`）与 Fastjson 1 序列化 Java `record` 为 `{}`（#32）**。
- **修复 URL 模板 query 末尾 `&` 丢失、`@Address` 端口覆盖/重置失效及 `@JSONBody String` 误按模板解析异常（#33）**。
- **修复 `ConverterBeanListener` 注册过晚、YAML `ForestJacksonConverter` 漏 `break` 覆盖 Spring `ObjectMapper` 与未自动注册 JSR310（#34）**。
- **修复自定义 `ForestLogHandler` 在 Spring/Solon/`@LogHandler` 绕过 DI 与 `DefaultFormConvertor` 子类无参构造缺失问题（#35）**。

### Changed
- **从 `forest-core` 移除冗余的 `cn.hutool:hutool-cache` 依赖（#2）**
  - 核查全仓主代码确认已零引用 `cn.hutool.cache.*`，将 `forest-core/pom.xml` 依赖收敛为 `cn.hutool:hutool-core`，以维持 v1.x 公开 API `ForestRequest.executeAsStream(Consumer3)` 的二进制与源码向后兼容。
- **仓库默认分支由 `master` 切换为 `main`**，同步更新 CI 工作流与文档引用。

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
