# 上游巡检与修复对账台账（Upstream Triage Ledger）

本文件用于持续追踪 `CodingOX/forest` 对原上游仓库（GitHub [`dromara/forest`](https://github.com/dromara/forest) 与 Gitee [`dromara/forest`](https://gitee.com/dromara/forest)）的巡检水位线、已采纳修复映射、已排查排除项以及延后决策，避免后续版本迭代时重复排查或遗漏追踪。

> **使用规范**：后续每次巡检上游时，仅需增量核查「上次巡检水位线」之后的新增 Commit / Issue / PR，并将裁定结果滚动回填到本表。

---

## 1. 上游巡检水位线

| 上游仓库 | 最近巡检日期 | 已核查截止 Commit / 节点 | 说明 |
| :--- | :--- | :--- | :--- |
| Gitee `dromara/forest`（上游主仓） | 2026-12-15 | `master` `87f82131`（2026-10-19）、Release `1.8.1`、`release/1.8.2`、Open PR `!133`–`!135`、近期 Open Issues | 上游实际活跃主仓；`v1.9.0` 已同步其中全部向后兼容修复，破坏性变更（SB4 / 去 FJ1 / 去 Hutool）划入 `v2.0.0` |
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

---

## 4. 明确延后 / 暂不纳入 v1.9.0 清单

| 上游来源与编号 | 内容摘要 | 归属决策 | 理由 |
| :--- | :--- | :--- | :--- |
| GitHub `#255` / Gitee `1.8.1`–`1.8.2`、`#IKK1P8` | Spring Boot 4 适配、`forest-jackson3`（Jackson 3 / Java 17）、合并移除 `forest-spring-boot3-starter` | **延后至 `v2.0.0`**（[#7](https://github.com/CodingOX/forest/issues/7)） | 破坏 1.x 模块坐标与 JDK 8 基线承诺 |
| Gitee `1.8.1` (`4f8ad12f`, `f9d86ead`) | 彻底移除 Fastjson 1.x 与 `hutool-core` 依赖 | **延后至 `v2.0.0`** | 移除 `hutool-core` 会破坏 1.x 公开 API `ForestRequest.executeAsStream(Consumer3)`；移除 Fastjson 1 会影响存量 1.x 用户 |
| GitHub `#183` / Gitee `#IJOBAW` | Apache HttpClient 5 支持 | **延后至 `v2.0.0+`**（见 [ADR-0001](adr/0001-apache-httpclient5-strategy.md) / [#8](https://github.com/CodingOX/forest/issues/8)） | `v2.0.0` 优先交付零依赖 JDK 17/21 原生 `java.net.http.HttpClient`，HC5 按需拆独立 SPI 模块 |
| Gitee `#IAXZAA` | 为 OkHttp 强制设置默认 `callTimeout` | **暂缓评估** | 对全部请求默认加总超时会误杀大文件上传/下载与长连接，如后续支持应作为显式可选配置设计 |
| Gitee `#IK8552` | 上游 `1.8.1` 在 `ForestScannerRegister` 中 `basePackages = new ArrayList<>()` 引发公共库 `@ForestScan` 失效 | **已规避**（[#21](https://github.com/CodingOX/forest/issues/21)） | 本仓未采用上游的静态重置写法，改用按 `BeanDefinitionRegistry` 隔离 + 显式包累加机制，从根源避免该回归 |
