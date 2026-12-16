# 上游巡检与修复对账台账（Upstream Triage Ledger）

本文件用于持续追踪 `CodingOX/forest` 对原上游仓库（GitHub [`dromara/forest`](https://github.com/dromara/forest) 与 Gitee [`dromara/forest`](https://gitee.com/dromara/forest)）的巡检水位线、已采纳修复映射、已排查排除项以及延后决策，避免后续版本迭代时重复排查或遗漏追踪。

> **使用规范**：后续每次巡检上游时，仅需增量核查「上次巡检水位线」之后的新增 Commit / Issue / PR，并将裁定结果滚动回填到本表。

---

## 1. 上游巡检水位线

| 上游仓库 | 最近巡检日期 | 已核查截止 Commit / 节点 | 说明 |
| :--- | :--- | :--- | :--- |
| Gitee `dromara/forest`（上游主仓） | 2026-12-15 | `master` `87f82131`（2026-10-19）、Release `1.8.1`、`release/1.8.2`、Open PR `!133`–`!135`、**全量 207 条活跃 Issue（`open` 176 + `progressing` 31）** | 上游实际活跃主仓；已完成全部 207 条活跃 Issue 源码核验，有效待修项已归档为本仓 `#23`–`#39`（`v1.9.0`），破坏性变更（SB4 / 去 FJ1 / 去 Hutool）划入 `v2.0.0` |
| GitHub `dromara/forest`（镜像/社区仓） | 2026-12-15 | `master` `52d68e97`（2025-10-10，`v1.8.0`）、Open Issues `#50`–`#267`、Open PRs `#246`–`#268` | 代码停在 `v1.8.0`，但社区仍持续在 GitHub 提交 Issue 与 PR |

---

## 2. 已采纳并修复清单

### v1.9.0（2026-12-15）

| 上游来源与编号 | 问题摘要 | 本仓 Issue | 落地状态与关键提交 |
| :--- | :--- | :--- | :--- |
| GitHub `#196`, `#253`, `#183` / Gitee `#IJOBAW` | OkHttp 升级 `4.12.1`、构建插件现代化、HttpClient 5 演进评估（ADR-0001）与 Boot 2.7 / 4.x 兼容性说明 | [#1](https://github.com/CodingOX/forest/issues/1) | 已解决（`adc22aca`、`a18858c3`、`docs/adr/0001-apache-httpclient5-strategy.md`） |
| 上游依赖清理（保留 v1.x `Consumer3` 兼容） | 从 `forest-core` 移除未使用的 `hutool-cache` 依赖 | [#2](https://github.com/CodingOX/forest/issues/2) | 已解决（`c27b1a40`） |
| GitHub `#266`, `#252` | 文件上传中文文件名乱码、单文件上传退回 ASCII、RFC 5987 `filename*` 双写兼容 | [#3](https://github.com/CodingOX/forest/issues/3) | 已解决（`4e8d1647`、`389ef662`） |
| GitHub `#235` | 异步请求（线程池 / Kotlin 协程 / 异步 SSE / `ForestFuture`）自动透传 SLF4J MDC，修复 Kotlin channel 泄漏与 `ForestURL` 无 SLF4J 降级 | [#4](https://github.com/CodingOX/forest/issues/4) | 已解决（`16e25cff`、`6f4fc7b1`） |
| GitHub `#261` (PR `#262`), `#256`, `#245`, `#254` / Gitee `#IK823V` (`!135`) | OAuth2 `HEADER_NO_PREFIX`、IPv6 字面量 URL 与 host 规范化、Cookie 过期/保留名、ContentType 多参数与非法 charset 回退 | [#5](https://github.com/CodingOX/forest/issues/5) | 已解决（`e804c6eb`、`6f4fc7b1`、`a18858c3`） |
| 本仓基础设施治理 | Surefire 3.5.2 升级、离线测试分组隔离与双并行 CI 门禁（含 Boot 2.7 与 `forest-spring`） | [#6](https://github.com/CodingOX/forest/issues/6) | 已解决（`05344f70`、`7ad756fa`、`51182d68`、`5e58a169`、`183a1133`、`a35dd909`） |
| GitHub `#253`, `#217`, `#185` / Gitee `5efaa5b5`, `76dd09ee` | 解除根 POM Boot 2.7 BOM 污染，兼容范围内全量依赖 CVE 治理 | [#9](https://github.com/CodingOX/forest/issues/9) | 已解决（`248c71b2`、`409d4d55`） |
| 本仓 SSE 契约回归治理 | `ForestSSE.listen()` 非 2xx（401/429/500/最终 3xx）前置默认成功判定、有界 1 MiB 错误流缓冲与连接释放 | [#10](https://github.com/CodingOX/forest/issues/10) | 已解决（`d678585e`、`67741aaf`、`c5216114`） |
| 本仓地址优先级治理 / Gitee `!109` (`ea3cd9b7`) | 全局 `base-address-*`、接口级 `@Address` 与 `@BaseRequest(baseURL)` 优先级、`basePath`/`userInfo` 隔离与 Boot 2.7 `TestBinding` 适配 | [#11](https://github.com/CodingOX/forest/issues/11) | 已解决（`bdc96a4e`、`4c4a5e1f`、`a18858c3`、`a35dd909`） |
| Gitee `#ID5HFP` (`d4d52218`) | OkHttp 后端 `@DataFile` 流式上传防 OOM（`OkHttpStreamingBody`） | [#19](https://github.com/CodingOX/forest/issues/19) | 已解决（`b0bd54b7`） |
| Gitee `#IDPCOM` (`280a0dd1`), `!113` (`0f0d20ba`) | `DefaultAutoConverter` / `DefaultBinaryConverter` / `ForestJacksonConverter(InputStream)` 忽略 `charset` 乱码 | [#19](https://github.com/CodingOX/forest/issues/19) | 已解决（`b0bd54b7`） |
| Gitee `#IDFNEV` (`1fcbe366`), `!132` (`889fbc8b`), `!112` (`440c6382`) | `OkHttp3BodyBuilder` 3 处缺陷（`isBlank` 反转、非法 Content-Type 与无界缓存、`"text/pain"` 拼写）+ HttpClient multipart 缺 `boundary` | [#19](https://github.com/CodingOX/forest/issues/19) | 已解决（`b0bd54b7`） |
| GitHub `#122` | `OkHttp3ForestResponse` 构造 `ContentType` 丢失 `boundary` 等响应参数 | [#19](https://github.com/CodingOX/forest/issues/19) | 已解决（`b0bd54b7`） |
| Gitee `!108` (`f9ed2bd1`), `b1f1d6b0` | `AsyncHttpExecutor` 线程池异常兜底（保留 MDC 且防重复 `onError`）+ 双后端同步异常透传统一 | [#20](https://github.com/CodingOX/forest/issues/20) | 已解决（`84a30042`） |
| Gitee `!109` (`ea3cd9b7`), `#IJN74H` (`3e2582fb`), `#IDPICX` (`33e81227`) | `ForestURL.setScheme`/`setAddress` 刷新 SSL 标记（HTTPS 默认端口 443）、Elvis `@Var` 判空、JSONPath 空值/缺键 NPE | [#20](https://github.com/CodingOX/forest/issues/20) | 已解决（`84a30042`） |
| Gitee `#IKBEIY`, GitHub `#170` | `ForestDynamicURL` 并发安全发布（`ReentrantLock`）、`ForestProxy.cacheKey()` 区分协议/账号/字符集、`SocksAuthenticator` 空密码 NPE | [#20](https://github.com/CodingOX/forest/issues/20) | 已解决（`84a30042`） |
| Gitee `#IKREI6` (`!133`), `#IJU9G5` (`af47aee1`), `#ID6FBJ` (`8aa4de18`) | `URLEncoder` 仅认 ASCII 数字、接口级 `@LogEnabled` 补齐 7 项属性、移除 `MethodLifeCycleHandler` 裸 `printStackTrace()` | [#20](https://github.com/CodingOX/forest/issues/20) | 已解决（`84a30042`） |
| GitHub PR `#268`, `#151` | `ForestResponse.getFilename()` 路径穿越纵深剥离（保留 `getRawFilename()` 供严格拦截）、`BasicAuth` 空密码防 `"null"` | [#20](https://github.com/CodingOX/forest/issues/20) | 已解决（`84a30042`） |
| Gitee `#IJU8UT` (`67b4c2af`), `ea3cd9b7`（规避 `#IK8552`） | `ClientFactoryBean` 标记 `ROLE_INFRASTRUCTURE`、`ForestConfiguration.createNewConfiguration`、Boot 2/3 `ForestScannerRegister` 按 `BeanDefinitionRegistry` 隔离 | [#21](https://github.com/CodingOX/forest/issues/21) | 已解决（`3ba049d9`） |

### v1.9.0 待处理队列（Gitee 全量 207 条活跃 Issue 源码核验建单，2026-12-15）

| 上游来源与编号（Gitee `dromara/forest`） | 问题摘要 | 本仓 Issue | 分类与状态 |
| :--- | :--- | :--- | :--- |
| `#I8S4IK`, `#I709IX`, `#I9406M`, `#I6C5ZS`, `#ICLX0X`, `#IBNEFV`, `#I7MV2Z`, `#I6DRCR`, `#I64FJL`（次级路径） | `MethodLifeCycleHandler` 异常覆盖/吞没、`ForestResponse<T>` 泛型擦除（`getResultOpt`）、反序列化失败静默回退 `String` 与异步 `OnError` 异常静默丢失 | [#23](https://github.com/CodingOX/forest/issues/23) | `bug` / 已解决（`512c184d`） |
| `#I6NLW6`, `#I9KC59` | `@DownloadFile` 在 HttpClient 后端经 `HttpclientEntity` 全量缓冲至 `ByteArrayOutputStream` 导致大文件下载 OOM | [#24](https://github.com/CodingOX/forest/issues/24) | `bug` / 已解决（`10f4f9a5`） |
| `#I8AQ66`（附 `#I5F81D` 核查发现 `expireTime.getNano()`） | `FixedRequestPool` 高并发不成对 `finish()` 致 `runningPoolSize` / `route.requestCount` 负值、中断队列泄漏、HttpClient 重试死锁与缓存 TTL 单位 Bug | [#25](https://github.com/CodingOX/forest/issues/25) | `bug` / 已解决（`5fc5cf8a`） |
| `#I6MTG1` | `@DecompressGzip` 双后端 `setupGzip()` 条件反转、HttpClient 初始化顺序错误及非 `String` 返回类型未解压 | [#26](https://github.com/CodingOX/forest/issues/26) | `bug` / 已解决（`dc4da846`） |
| `#I7E7SZ`, `#I63WWN` | `ForestCookieHeader` 缺 `clone()` 致重定向 Cookie 丢失/置空；`ForestProxy` 自定义 Header 无用户名崩溃且未正确注入代理隧道 | [#27](https://github.com/CodingOX/forest/issues/27) | `bug` / 已解决（`9981967c`, `d389ed2c`） |
| `#I7HPVP`, `#I6OFJX`, `#I7STQK` | HttpClient 未设 `SocketConfig.soTimeout` 致 TLS/代理握手无限阻塞、`ForestRequest.clone()` 漏拷超时、`timeout=-1` 在 OkHttp3 崩溃 | [#28](https://github.com/CodingOX/forest/issues/28) | `bug` / 已解决（`d389ed2c`） |
| `#IAI8DP`, `#ID10SV`, `#ICNO3S`, `#I4JXBB`, `#IB34LB`（附 `#I5XY82`/`#I6WWDN` 残留） | `List<MultipartFile>` 上传 NPE、Multipart `boundary`/空表单残留边界、二进制直传缺 `OnProgress`、OkHttp `form-data` 日志不打印文本值 | [#29](https://github.com/CodingOX/forest/issues/29) | `bug` / 已解决（`86ad4bc8`） |
| `#ICXAKF`, `#IAB3KI`, `#IA5IKK`, `#I8C4K5`, `#I4M4VN` | `InterfaceProxyHandler.processBaseAnnotation` 递归条件恒假致组合注解 `@BaseRequest`/`@BaseLifeCycle` 失效、`@OverrideAttribute` 缺陷与 `ReflectUtils` 反射开销 | [#30](https://github.com/CodingOX/forest/issues/30) | `bug` / 已解决（`ca4ce2f0`） |
| `#I81IQA`, `#I64ESJ`, `#I8JPSD`, `#ICW4OH` | `ContentType.isStream()` 误判 `application/stream+json`、自定义 `Content-Type` 参数丢失/解析崩溃、`DefaultAutoConverter` 跳过 `Object.class` JSON 与隐藏死循环 | [#31](https://github.com/CodingOX/forest/issues/31) | `bug` / 已解决（`b9064d2a`, `86ad4bc8`） |
| `#I6UATG`, `#I8ZJX8` | XML/Text 编码器丢弃或破坏 `BinaryRequestBody`（`byte[]`）与 Fastjson 1 序列化 Java `record` 为 `{}` | [#32](https://github.com/CodingOX/forest/issues/32) | `bug` / 已解决（`866dbd74`, `13350f3b`） |
| `#IA5M81`, `#I908TD`, `#IKATR5` | URL 模板 query 末尾 `&` 被 `split("&")` 吞并、`@Address` 端口覆盖/重置失效、`@JSONBody String` 误按模板解析异常 | [#33](https://github.com/CodingOX/forest/issues/33) | `bug` / 已解决（`ed616734`, `866dbd74`） |
| `#IARBQ5`, `#I8RQ9B`, `#I8743A` | `ConverterBeanListener` 注册过晚、`ForestBeanRegister.registerConverter` 漏 `break` 覆盖 Spring `ObjectMapper` 与 `ForestJacksonConverter` 未自动注册 JSR310 | [#34](https://github.com/CodingOX/forest/issues/34) | `bug` / 已解决（`13350f3b`） |
| `#IB86H1`, `#IASFG0`, `#IBDR6F` | 自定义 `ForestLogHandler` 在 Spring/Solon/`@LogHandler` 绕过 DI、`DefaultFormConvertor` 子类无参构造缺失导致 `InstantiationException` | [#35](https://github.com/CodingOX/forest/issues/35) | `bug` / 已解决（`bde16602`） |
| `#ID76U8`, `#I673RM` | 为 `Interceptor` / 生命周期新增向后兼容默认方法 `getOrder()` 并支持稳定排序 | [#36](https://github.com/CodingOX/forest/issues/36) | `enhancement` / 已解决（`f197acd3`） |
| `#I57HTQ`, `#I8QP56` | `@HTTPProxy` 新增 `enabled` 动态条件开关，以及 `@OAuth2` 复用业务 `ForestConfiguration` 与代理 | [#37](https://github.com/CodingOX/forest/issues/37) | `enhancement` / 已解决（`024b72d8`） |
| `#ID2QAI`, `#I7XA84`, `#ICYE4I` | Spring Boot `forest.enabled` 开关、`ForestConfigurationCustomizer` 扩展点与 `JSONConverterSelector` 多实现冲突 `WARN` 提示 | [#38](https://github.com/CodingOX/forest/issues/38) | `enhancement` / 已解决（`6ef36e6a`） |
| `#ICVRS2` | 扩展 `ForestCookieStorage` 默认重载传入 `ForestRequest`，支持多用户/多租户 Cookie 隔离 | [#39](https://github.com/CodingOX/forest/issues/39) | `enhancement` / 已解决（`286ce6eb`） |

### v1.8.1（2026-12-14）

| 上游来源与编号 | 问题摘要 | 落地版本与提交 |
| :--- | :--- | :--- |
| GitHub `#267` | `@DownloadFile` 远端 `Content-Disposition` 路径穿越任意文件写入漏洞（CWE-22） | `1.8.1`（`3d9dc61d`） |
| GitHub `#249` (PR `#263`) | 新增 `ForestRequest.addRawBody(String)` 跳过模板解析发送 `{}` / `${...}` | `1.8.1`（`3d9dc61d`） |
| GitHub `#247`, `#257` (PR `#258`) / Gitee `#IA7J6V`, `#IC2WVR` | Spring Boot `ForestAutoConfiguration` `BeanPostProcessor` 改为 `static` 消除启动自动代理警告 | `1.8.1`（`76f76814`） |
| GitHub `#248` | 高并发 `urlTemplate is null` NPE（`ForestCache` 改用 `ReentrantLock` + 有界 LRU 替代 Hutool `LRUCache`） | `1.8.1`（`3d9dc61d`） |
| GitHub `#236` | 补齐 HTTP 307 / 308 重定向支持并保持原方法与请求体 | `1.8.1`（`3d9dc61d`） |
| GitHub `#230` (PR `#265`) | URL Query 参数值中 `+` 正确编码为 `%2B` | `1.8.1`（`3d9dc61d`） |

---

## 3. 已排查无需处理清单（基线源码已修复 / 已过时）

| 上游来源与编号 | 原问题摘要 | 核查日期 | 源码核实依据 |
| :--- | :--- | :--- | :--- |
| GitHub `#128` | `ReflectUtils.isForestBaseAnnotation(Annotation)` 自递归 `StackOverflowError` | 2026-12-15 | `ReflectUtils.java:391` 已重构为 `isForestBaseAnnotation(Class<?>)`，无自递归重载 |
| GitHub `#187` | `ForestURL.getAuthority()` 中 80/443 端口与 `ssl` 条件可疑 | 2026-12-15 | `ForestURL.java:771-775` 已修正为 `(port == 80 && ssl) \|\| (port == 443 && !ssl)` |
| Gitee `#IB2108` | 302 自动重定向 `OkHttp3Executor.prepareHeaders` 传 `null` header 值报 NPE | 2026-12-15 | `OkHttp3Executor.java:180-182` 已有 `if (headerValue != null)` 判空保护 |
| GitHub `#264` | 第三方项目推广邀请（非代码问题） | 2026-12-15 | 非功能/缺陷类 Issue，直接忽略 |
| Gitee `#IK1IVL` | `ForestSSE` 引入 `commons-collections` 3.x 老包 | 2026-12-15 | `ForestSSE.java:3,755` 已改为 `CollectionUtil`，全仓零 `commons-collections` 依赖 |
| Gitee `#IBPYV4` | Solon `ForestConfiguration` 与 `Forest.config()` 实例不一致 | 2026-12-15 | `ForestBeanBuilder.java:58-64` 已改为 `Forest.config(id)`（commit `2b3d05b8`） |
| Gitee `#I9FXQ2` | Spring Boot 3 `ForestAutoConfiguration` `@Resource` 失效致 NPE | 2026-12-15 | 已移除 `@Resource` 并改为 `static @Bean` 构造/参数注入（`bd04181e` / `76f76814`） |
| Gitee `#I8PLLL` | 拦截器 `onSuccess` 无法将响应结果设为 `null` | 2026-12-15 | `ForestResponse.java:152,535-541` 已改用 `volatile Optional<T> result`（`3aace407`） |
| Gitee `#IAP6BK` | 302 重定向响应头无 `Location` 报 NPE | 2026-12-15 | `ForestResponse.java:284-303` 与 `ResponseHandler.java:34-40` 已判空且保活响应（`409d4d55`） |
| Gitee `#I8S3K6`, `#I8NHWH` | 接口与方法同名注解未遵循方法覆盖接口 | 2026-12-15 | `ForestRequest.java:4830-4837` 已覆盖 `attributeTemplates`（`3202c350` / `bdc96a4e`） |
| Gitee `#I5WC6U` | `@BaseRequest` 中 `connectTimeout`/`readTimeout` 不生效 | 2026-12-15 | `BaseRequestLifeCycle.java:39-60` 与 `ForestMethod.java:1126-1140` 已修复（`c3680582`） |
| Gitee `#I4O976` | `@OAuth2` 仅标在接口类上调用抛 NPE | 2026-12-15 | `OAuth2LifeCycle.java:219` 已移除旧 `oAuth2Client` 字段并支持接口级属性收集（`ad407e38`） |
| Gitee `#I8JAUX` | `x-www-form-urlencoded` 参数以 `%` 结尾漏编码 | 2026-12-15 | `URLEncoder.java:255,277-304` 对末尾 `%` 正确编码为 `%25` |
| Gitee `#I9601K`, `#I4U8GA` | `protobuf-java` 传递依赖版本过低冲突 | 2026-12-15 | `pom.xml:97` 已升级 `3.25.9` 且 `forest-core/pom.xml:152-163` 为 `provided` 作用域 |
| Gitee `#I81PTQ` | `ForestJacksonConverter` 新增 `ObjectMapper` 注入能力 | 2026-12-15 | 已通过 `ForestJacksonConverter(ObjectMapper)` 构造器解决（`76ebe931`） |
| Gitee `#I7OMGL`, `#I60NUP`, `#I64WMA` | `AddressSource` 双斜杠、`basePath` 含完整 URL、`${shopName}` 多 `/` | 2026-12-15 | 已分别在 `ForestAddress.java:81-106`、`a1066510`、`e804c6eb` 修复 |
| Gitee `#I90MUX`, `#I6EUYS` | `response.getContentLength()` 取值为 0 | 2026-12-15 | `OkHttp3ForestResponse.java:74`（`9a5b6951`）与 `HttpclientForestResponse.java:58`（`c5216114`）已修复 |
| Gitee `#I6WWDN` | 编程式 `addFile(name, file, filename)` 自定义文件名不生效 | 2026-12-15 | `ForestRequest.java:4070-4088` 与 `FileMultipart.java:15-27` 已正确使用 `filename` |
| Gitee `#ICNOYE` | HttpClient 后端响应体日志不打印 | 2026-12-15 | `SyncHttpclientRequestSender.java:100-105` 与 `TestLog.java:303-321` 已正常输出（Starter 绑定于 `a4a60557` 修复） |
| Gitee `#I6O1LE`, `#I65B1R`, `#I4Q8M7`, `#I3VRC0` | IPv6 URL、Query `+` 编码、中文文件名上传乱码、Boot BPP 警告 | 2026-12-15 | 已分别在 `#5`、`1.8.1`（`3d9dc61d`）、`#3`、`1.8.1` & `#21` 解决 |
| Gitee `#IA7JAA`, `#IAOQT6`, `#IBJBCA`, `#I65XUP`, `#IBGTDB`, `#I6XGW1` | 多 Profile 属性占位符、无 path 补 `/`、`@Body` 表单、`TypeReference` 擦除、SLF4J 2 绑定 | 2026-12-15 | 经源码核验均为使用方式/Java 擦除/依赖环境问题，非当前 `dev` 缺陷 |

---

## 4. 明确延后 / 暂不纳入 v1.9.0 清单

| 上游来源与编号 | 内容摘要 | 归属决策 | 理由 |
| :--- | :--- | :--- | :--- |
| GitHub `#255` / Gitee `1.8.1`–`1.8.2`、`#IKK1P8` | Spring Boot 4 适配、`forest-jackson3`（Jackson 3 / Java 17）、合并移除 `forest-spring-boot3-starter` | **延后至 `v2.0.0`**（[#7](https://github.com/CodingOX/forest/issues/7)） | 破坏 1.x 模块坐标与 JDK 8 基线承诺 |
| Gitee `1.8.1` (`4f8ad12f`, `f9d86ead`) | 彻底移除 Fastjson 1.x 与 `hutool-core` 依赖 | **延后至 `v2.0.0`** | 移除 `hutool-core` 会破坏 1.x 公开 API `ForestRequest.executeAsStream(Consumer3)`；移除 Fastjson 1 会影响存量 1.x 用户 |
| GitHub `#183` / Gitee `#IJOBAW` | Apache HttpClient 5 支持 | **延后至 `v2.0.0+`**（见 [ADR-0001](adr/0001-apache-httpclient5-strategy.md) / [#8](https://github.com/CodingOX/forest/issues/8)） | `v2.0.0` 优先交付零依赖 JDK 17/21 原生 `java.net.http.HttpClient`，HC5 按需拆独立 SPI 模块 |
| Gitee `#IAXZAA` | 为 OkHttp 强制设置默认 `callTimeout` | **暂缓评估** | 对全部请求默认加总超时会误杀大文件上传/下载与长连接，如后续支持应作为显式可选配置设计 |
| Gitee `#IK8552` | 上游 `1.8.1` 在 `ForestScannerRegister` 中 `basePackages = new ArrayList<>()` 引发公共库 `@ForestScan` 失效 | **已规避**（[#21](https://github.com/CodingOX/forest/issues/21)） | 本仓未采用上游的静态重置写法，改用按 `BeanDefinitionRegistry` 隔离 + 显式包累加机制，从根源避免该回归 |
| Gitee `#IJVO3K` | Spring Boot 4.1.0 下 JSON 转换报错 | **延后至 `v2.0.0`**（[#7](https://github.com/CodingOX/forest/issues/7)） | 与 `#IKK1P8` 同属 Spring Boot 4 / Jackson 3 适配范畴 |
| Gitee `#I8X3YS` | `@Query` 枚举参数默认按自定义 JSON 序列化器而非 `toString()` 序列化 | **暂缓评估** | 直接更改默认枚举 Query 序列化可能破坏存量依赖 `Enum.name()`/`toString()` 的接口契约，如需支持应设计显式开关 |
| Gitee `#I64ESJ`（NDJSON）、`#I7NW6L`、`#I85XWK`、`#I7U45G`、`#I63VG0`、`#I6910Y`、`#I4EHKL`、`#IBW5A7` | 多行 NDJSON 流消费、WebSocket 客户端、Nacos/Spring Cloud 服务发现、分片断点续传、SOAP | **延后至 `v2.0.0+`** | 属于独立新特性/大架构演进，不属于 `v1.9.0` 稳定化修复范围 |
