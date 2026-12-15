# Forest 仓库专属审阅红线与工程不变式

本清单同时作为**主控起草方案自检表**与**Astra / Carbon 对抗审阅的必查项**。

## 1. 编译与依赖基线

- **JDK 8 编译基线**：`forest-core` 面向 JDK 8 编译目标，禁止使用 JDK 9+ API（如 `List.of`、`Map.of`、`InputStream.transferTo`、`Path.of`、`var`、`String.isBlank`、`Optional.isEmpty` 等）。
- **SLF4J-free 类路径降级**：`forest-core` 禁止直接引用 `org.slf4j.LoggerFactory`，日志统一走 `com.dtflys.forest.logging.ForestLogger.getLogger(...)`，并尊重 `request.getLogConfiguration().isLogEnabled()`。
- **OkHttp 4.x+ / Apache HttpClient 4.5.x 基线**：双后端改动必须核对两端实现是否对称，避免只修 OkHttp3 漏修 HttpClient（或反之）。

## 2. v1.x 公开 API 与行为兼容契约

- **不破坏既有公开/受保护签名**：`public` / `protected` 方法签名只增不删不改不兼容返回类型；若需扩展行为，提供新重载或默认方法并保留旧入口兼容（例如 `FixedRequestPool.awaitRequest/finish`、`DefaultBinaryConverter.convertToJavaObjectEx`）。
- **`Res` 与 `ForestResponse<T>` 父子接口统一**：涉及响应对象返回类型判断时，统一使用 `Res.class.isAssignableFrom(...)`，避免遗漏 `Res` 父接口。
- **下载与流式响应关闭归属**：`ForestResponseFactory.isUnclosedResponse` 对 `@DownloadFile` 会返回 `true`，因此判断框架是否应关闭响应时，必须检查**声明返回类型**（`!UnclosedResponse.class.isAssignableFrom(declaredReturnRawClass)`），绝不能仅靠运行时 `response instanceof UnclosedResponse`。
- **已有敏感单测契约**：
  - `TestBaseErrorClient`：返回 `ForestResponse<T>` 的接口在错误路径返回响应对象而非抛异常，且保留拦截器设置的 `result`。
  - `ProgressTest`：`ForestProgress.getRate()` 在 `totalBytes > 0` 时需保持 `currentBytes * 1.0F / totalBytes` 浮点语义。

## 3. 并发、资源与安全底线

- **资源句柄零泄漏**：所有 HTTP 响应、输入输出流、连接池槽位、临时文件在正常、异常、重定向、重试与中断路径下都必须有成对释放/清理，且关闭异常不得覆盖主业务异常（使用 `addSuppressed` 保护）。
- **无界缓冲防 OOM**：流式/下载/错误体读取严禁无上限缓存进堆内存。
- **重定向与重试状态隔离**：重试与重定向循环优先采用迭代结构（避免深递归），重试前必须正确释放旧连接与请求池槽位，重建不可复用的底层请求对象（如 OkHttp `Call`）。
- **路径与 Header 安全**：涉及文件名、URL、Cookie、Proxy Header 时注意路径穿越、CRLF 注入、空值与非标准字符防崩溃。

## 4. 测试与验证硬约束

- **全离线可重复**：新增单测必须零外网依赖，统一使用本地 `MockWebServer`（绑定 `127.0.0.1`）或纯内存替身，超时参数紧凑避免拖慢套件。
- **Maven 测试开关**：本仓库默认跳过单测，运行验证必须显式传 `-DskipTests=false`。
