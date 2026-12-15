---
status: accepted
date: 2026-12-15
issue: CodingOX/forest#1
---

# Apache HttpClient 5 演进策略与 v1.9.0 后端边界

## 背景与决策

在 v1.9.0（Issue #1）中，我们将 OkHttp 升级至 `4.12.1`（对齐 `okio:3.6.0` 与 `kotlin-stdlib:1.9.25`），**保留现有 Apache HttpClient `4.5.14`（`httpcore:4.4.16`）作为 `httpclient` 后端，不在 v1.9.0 原地替换或内置 Apache HttpClient 5**。

v2.0.0 阶段优先落地零依赖、虚拟线程友好的 JDK 17/21 原生 `java.net.http.HttpClient` 后端（Issue #8）；若社区或企业场景后续确有 Apache HttpClient 5 诉求，将在引入后端 SPI 后以**独立可选模块 `forest-backend-httpclient5`** 形式交付，而非耦合进 `forest-core`。

## 现状耦合盘点

基于 `forest-core` 源码核查，现有 `httpclient` 后端与 `org.apache.http.*` 存在三层耦合：

1. **后端实现层（25 个类）**：`com.dtflys.forest.backend.httpclient.*` 下的连接池（`HttpclientConnectionManager`）、自定义 Socket 工厂（`ForestSSLConnectionFactory` / `ForestConnectionFactory`）、实体请求（`HttpclientRequestWithBodyEntity`）、Multipart 构造（`HttpclientBodyBuilder` / `HttpclientMultipartFileBody` / `HttpclientMultipartCommonBody`）以及同步发送与流式响应（`SyncHttpclientRequestSender` / `HttpclientUnclosedResponse`）全部直接依赖 HC4 API。
2. **公开扩展契约层**：`@HttpClient(client = HttpClientProvider.class)`、`HttpClientProvider extends BackendClientProvider<org.apache.http.client.HttpClient>` 及 `ForestRequest.backendClient(HttpClient)` 将 HC4 类型暴露为 1.x 公开 API，原地替换会造成破坏性二进制不兼容。
3. **跨后端隐式耦合（关键发现）**：
   - `com.dtflys.forest.ssl.SSLUtils`（L4-L6, L59-L68）在构建自定义 KeyStore SSLContext 时直接调用了 `org.apache.http.conn.ssl.{SSLContextBuilder, SSLContexts, TrustSelfSignedStrategy}`，该工具类同时被 `okhttp3` 后端共享——这意味着在解除此耦合前，排除 `httpclient` 会影响 `okhttp3` 的自定义证书路径（注：`SSLUtils.customSSL` 已初始化纯 JDK `KeyManagerFactory` / `TrustManagerFactory`，可直接改为纯 `javax.net.ssl` 实现）。
   - `com.dtflys.forest.backend.HttpBackendSelector` 硬编码了 `httpclient` 与 `okhttp3` 两个类名，尚未提供 `ServiceLoader` SPI 扩展点。
   - `forest-core/pom.xml` 中的 `org.apache.httpcomponents:httpclient-cache:4.5.14` 在全仓源码中无任何引用，可在 v2.0.0 移除。

## Apache HttpClient 4 → 5 不兼容技术点

若接入 HttpClient 5（`org.apache.hc.client5:httpclient5`），需完整重写以下 5 块核心机制：

| 维度 | HttpClient 4.5.x（当前） | HttpClient 5.x（目标差异） |
| --- | --- | --- |
| 包名与坐标 | `org.apache.httpcomponents:{httpclient,httpcore,httpmime}` / `org.apache.http.*` | `org.apache.hc.client5:httpclient5`（已内嵌 multipart）/ `org.apache.hc.client5.*`、`org.apache.hc.core5.*` |
| 连接池与动态 SSL/SOCKS | `Registry<ConnectionSocketFactory>` + `HttpContextUtils` 按请求动态构造 `SSLConnectionSocketFactory` | `PoolingHttpClientConnectionManagerBuilder` + `TlsSocketStrategy` / `DefaultClientTlsStrategy`（5.4+ 废弃 `SSLConnectionSocketFactory`），按请求切换证书与 SOCKS 需重新设计连接路由/策略 |
| 超时配置模型 | `RequestConfig` 同时持有 `connectTimeout` 与 `socketTimeout`，支持请求级覆盖 | `connectTimeout` / `socketTimeout` 迁移至连接管理器层的 `ConnectionConfig`，`RequestConfig` 仅保留 `responseTimeout` 与 `connectionRequestTimeout`，按请求动态超时需自定义 `ConnectionConfig` 解析器 |
| 执行与流式/SSE 所有权 | `HttpClient.execute(request, context)` 直接返回 `HttpResponse`，由 `HttpclientUnclosedResponse` 延迟释放 | 5.2+ 废弃直接返回 `CloseableHttpResponse` 的 `execute`，推荐回调式 `HttpClientResponseHandler`；长连接 SSE / 流式下载需改用 `executeOpen` 显式接管响应生命周期 |
| Multipart 编码 | `httpmime` + `HttpMultipartMode.RFC6532` + `FormBodyPartBuilder` | `org.apache.hc.client5.http.entity.mime.*` + `HttpMultipartMode.EXTENDED`，需逐项回归 UTF-8 文件名与 `filename*` 报文契约（#3） |

## 备选方案对比

- **方案 A：v1.9.0 原地将 `httpclient` 替换为 HttpClient 5（否决）**
  - 直接破坏 `HttpClientProvider` / `@HttpClient` 公开 API，违背 1.x 次版本向后兼容承诺；同时迫使所有 1.x 下游应用同步改造自定义代理/连接池代码。
- **方案 B：v1.9.0 在 `forest-core` 内同时内置 HC4 与 HC5（否决）**
  - 会让 `forest-core` 同时传递引入 HC4、HC5、OkHttp 4 与 Kotlin stdlib 四套重依赖，显著扩大依赖树与冲突面；且与 v2.0.0 规划的 JDK 原生 `java.net.http.HttpClient`（Issue #8）定位高度重叠，维护三套内置后端投入产出比过低。
- **方案 C：v1.9.0 保留 HC4 + 升级 OkHttp 4.12.1，v2.0.0 先做 SPI 解耦与 JDK 原生后端，HC5 按需拆独立模块（采纳）**
  - v1.9.0 对 Apache HttpClient 4 公开 API（`HttpClientProvider` / `@HttpClient`）保持 100% 向后兼容；同时将 OkHttp 后端基线抬升至 `4.x`（`4.12.1`，消除历史 CVE 与 eMudhra 证书问题）。**注意**：OkHttp 3.x（如 Spring Boot ≤ 2.6 默认管理的 `3.14.9`）不再受支持，使用 `okhttp3` 后端需 OkHttp 4.x+（Boot 2.7+），若无法升级可切换至 `httpclient` 后端。
  - 若纯 Java 业务希望完全零 Kotlin/Okio 依赖，可在排除 `com.squareup.okhttp3:okhttp` 后仅保留 `httpclient`（本次已同步清除 `HttpclientMultipartFileBody` 中残留的 `okio` 未使用引用）。

## 演进路线与下游影响

### v2.0.0 前置解耦清单（进入 #8 或独立 HC5 模块前完成）

1. **SSL 工具去 HC4 化**：将 `SSLUtils.customSSL()` 改为纯 JDK `javax.net.ssl.SSLContext` 初始化，彻底切断 `okhttp3` 后端对 `org.apache.http.conn.ssl` 的隐式依赖。
2. **后端选择 SPI 化**：在 `HttpBackendSelector` 中增加 `ServiceLoader<HttpBackend>` 自动发现与优先级机制，使新增后端无需侵入 `forest-core`。
3. **契约测试 TCK 化**：复用 `TestBackendContract` / `TestSSEProtocolEdgeCases` / `TestChineseFilenameUpload` 形成后端通用验收套件，要求新后端（JDK HttpClient 或未来的 `forest-backend-httpclient5`）全量通过。

### v1.9.0 OkHttp 4.12.1 依赖边界说明

- **纯 Java / Spring Boot 3.5 / Solon 3 下游**：直接依赖 `forest-core` 或对应 Starter 时，自动解析为 `okhttp:4.12.1` + `okio:3.6.0` + `kotlin-stdlib*:1.9.25`（若下游本身使用 Kotlin 2.x，下游自身声明优先级更高，可无缝覆盖）。
- **Spring Boot 2.7 下游提示（Maven 3 依赖仲裁说明）**：Maven 3 **不会**将依赖包（`forest-spring-boot-starter`）自身的 `<dependencyManagement>` 传递给外部业务工程（其仅在构建 starter 自身时生效）。因此凡继承 `spring-boot-starter-parent:2.7.x` 或导入 `spring-boot-dependencies:2.7.x` BOM 的下游项目，默认仍会被 Boot 2.7 BOM 仲裁至 `okhttp:4.9.3`（传递引入含 CVE-2023-3635 的 `okio:2.8.0`）与 `kotlin-stdlib:1.6.21`（`forest-core` 源码保持对 OkHttp 4.9.3–4.12.x 的二进制兼容）。**强烈建议 Boot 2.7 下游在业务根 POM 中显式覆盖 `<okhttp.version>4.12.1</okhttp.version>`（及 `<kotlin.version>1.9.25</kotlin.version>`）**以自动引入无 CVE 的 `okio:3.6.0`；同时 `forest-core` 不直接声明 `okio` 依赖，以保证纯 Java 用户排除 `okhttp` 后零 `okio`/`kotlin` 残留。
