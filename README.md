<p align="center">
<a href="https://github.com/CodingOX/forest">
    <img width="500" src="site/media/forest_main_logo.svg" alt="Forest Logo">
</a>
</p>

<p align="center">
<a href="https://central.sonatype.com/artifact/io.github.codingox/forest-core">
    <img src="https://img.shields.io/maven-central/v/io.github.codingox/forest-core?color=blue&label=Maven%20Central" alt="Maven Central">
</a>
<a href="https://github.com/CodingOX/forest/actions/workflows/ci.yml">
    <img src="https://github.com/CodingOX/forest/actions/workflows/ci.yml/badge.svg" alt="CI Build">
</a>
<a href="https://adoptium.net/">
    <img src="https://img.shields.io/badge/JDK-8%2B%20%7C%2017%2B%20(Boot%203)-yellow" alt="JDK">
</a>
<a href="LICENSE">
    <img src="https://img.shields.io/badge/license-MIT-green.svg" alt="License">
</a>
<a href="https://github.com/dromara/forest">
    <img src="https://img.shields.io/badge/forked%20from-dromara%2Fforest-lightgrey" alt="Forked from dromara/forest">
</a>
</p>

<h1 align="center">Forest - 声明式 HTTP 客户端框架（社区持续维护分支）</h1>

Forest 是一个高层、极简的声明式 Java HTTP 客户端框架。相比直接使用 HttpClient 或 OkHttp，您不再需要编写大量重复的底层请求代码，而是像调用本地 Java 接口方法一样发送 HTTP 请求。

---

## 关于本分支与维护愿景

> [!IMPORTANT]
> **分支来源与维护说明**：本仓库（[`CodingOX/forest`](https://github.com/CodingOX/forest)）Fork 自原上游项目 [`dromara/forest`](https://github.com/dromara/forest)（基线版本 `1.8.0` / commit `52d68e97`）。鉴于原上游仓库长期处于停更状态，**后续的日常维护、安全漏洞修复、Bug 修复与新版本发布将由 [`@CodingOX`](https://github.com/CodingOX) 持续负责**，并通过 Maven Central 坐标 `io.github.codingox` 稳定分发。

### 核心目标与愿景

1. **最大化向后兼容，适配最新 Spring 生态**
   - 保持原有 Java 包名（`com.dtflys.forest.*`）与核心注解 / API 语义不变，**原版 Forest 用户只需替换 Maven `groupId` 即可零代码成本平滑迁移**。
   - 在守护既有老项目兼容性的前提下，持续跟进并适配最新的 **Spring Boot 3.x** 与 **Spring Boot 4.x**（Spring Framework 6 / 7）及现代 JDK（JDK 17 / 21 虚拟线程友好）。
2. **AI 驱动推进，人工严格 Review（AI-Driven, Human-Reviewed）**
   - 本分支的所有代码迭代、历史 Issue 修复、重构优化与回归测试均由 **AI 高效驱动推进**。
   - **每一笔代码变更均经过维护者的人工 Review** 与 GitHub Actions CI 自动化验证，确保改动边界清晰、行为可预期、质量可控。
3. **开放协作，欢迎 Issue 与 PR**
   - 非常欢迎社区开发者提交 [Issue](https://github.com/CodingOX/forest/issues)（Bug 反馈、Spring 3/4 兼容问题、功能建议）或直接发起 [Pull Request](https://github.com/CodingOX/forest/pulls) 一起共建！
   - 版本变更记录详见 [CHANGELOG.md](CHANGELOG.md)，后续规划（`v1.9.0` / `v2.0.0`）公开追踪于 [GitHub Milestones](https://github.com/CodingOX/forest/milestones)。

---

## 文档与资源

- **版本变更日志**：[CHANGELOG.md](CHANGELOG.md)
- **上游排查与修复台账**：[docs/upstream-triage.md](docs/upstream-triage.md)
- **路线图与进度**：[GitHub Milestones](https://github.com/CodingOX/forest/milestones) / [GitHub Releases](https://github.com/CodingOX/forest/releases)
- **示例工程**：[forest-examples](forest-examples)（含 Spring Boot 2 / Spring Boot 3 / Solon / ChatGPT / DeepSeek 示例）
- **原版官方文档（用法参考）**：[https://forest.kim/](https://forest.kim/)（原上游社区文档，API 与注解用法完全适用）

---

## 从原版 Forest 迁移

由于本分支完整保留了 `com.dtflys.forest.*` 包名与注解定义，从原版 `com.dtflys.forest` 迁移无需修改任何业务代码，只需在 `pom.xml` 中将 `groupId` 替换为 `io.github.codingox` 并升级版本号即可：

```xml
<!-- 迁移前（原上游） -->
<!-- <groupId>com.dtflys.forest</groupId> -->

<!-- 迁移后（本维护分支） -->
<dependency>
    <groupId>io.github.codingox</groupId>
    <artifactId>forest-spring-boot3-starter</artifactId> <!-- Spring Boot 2 请用 forest-spring-boot-starter -->
    <version>1.9.0</version>
</dependency>
```

---

## 模块一览

以下核心模块均已发布至 Maven Central（`groupId: io.github.codingox`）：

| Artifact ID | 适用场景 | 最低 JDK |
| :--- | :--- | :--- |
| `forest-spring-boot3-starter` | Spring Boot 3.x 应用自动装配（推荐） | JDK 17+ |
| `forest-spring-boot-starter` | Spring Boot 2.7.x 应用自动装配 | JDK 8+ |
| `forest-core` | 非 Spring 环境或纯编程式 / 声明式核心库 | JDK 8+ |
| `forest-spring` | 原生 Spring Framework 集成 | JDK 8+ |
| `forest-solon-plugin` | Solon 3.x 插件集成 | JDK 8+ |
| `forest-jakarta-xml` | Jakarta XML 序列化扩展（适配 Spring Boot 3+） | JDK 17+ |
| `forest-jaxb` | `javax.xml.bind` JAXB 序列化扩展（适配 JDK 8 / Boot 2） | JDK 8+ |

> [!NOTE]
> Spring Boot 4 专属 Starter（`forest-spring-boot4-starter`）及 JDK 17/21 原生 `java.net.http.HttpClient` 后端已在 [v2.0.0 Milestone](https://github.com/CodingOX/forest/milestones) 规划推进中。

---

## 核心特性

- 同时支持**声明式接口注解**与**编程式链式调用**两种请求方式
- 支持 **OkHttp3** 与 **Apache HttpClient** 双底层后端，无缝切换
- 面向第三方 HTTP 接口调用，不依赖 Spring Cloud 或任何注册中心
- 支持全部常见 HTTP 方法：`GET`、`POST`、`PUT`、`DELETE`、`PATCH`、`HEAD`、`OPTIONS`、`TRACE`
- 内置文件上传（含多文件批量上传与进度监听）、安全文件下载（含路径穿越防护）、SSE 流式响应与异步调用
- 灵活的模板表达式、拦截器生命周期、过滤器、BasicAuth / OAuth2 与自定义注解扩展
- 支持 JSON（Fastjson2 / Fastjson1 / Jackson / Gson）、XML（JAXB / Jakarta XML）与 Protobuf 序列化
- 开箱即用的 Spring / Spring Boot 2 & 3 / Solon 集成

---

## 极速开始

以下示例基于 Spring Boot。

### 第一步：添加 Maven 依赖

**Spring Boot 3.x（JDK 17+）：**

```xml
<dependency>
    <groupId>io.github.codingox</groupId>
    <artifactId>forest-spring-boot3-starter</artifactId>
    <version>1.9.0</version>
</dependency>
```

**Spring Boot 2.7.x（JDK 8+）：**

```xml
<dependency>
    <groupId>io.github.codingox</groupId>
    <artifactId>forest-spring-boot-starter</artifactId>
    <version>1.9.0</version>
</dependency>
```

> [!IMPORTANT]
> v1.9.0 将 `okhttp3` 后端基线升级至 **OkHttp 4.x+**（不再兼容 Spring Boot ≤ 2.6 默认的 OkHttp 3.14.9；若需继续使用旧版 Boot 可切换至 `httpclient` 后端并排除 `okhttp`）。使用 `spring-boot-starter-parent:2.7.x` 或 `spring-boot-dependencies:2.7.x` BOM 的项目，建议在业务根 POM 中显式覆盖 `<okhttp.version>4.12.1</okhttp.version>`（及 `<kotlin.version>1.9.25</kotlin.version>`）以引入无 CVE-2023-3635 的 `okio:3.6.0`。

### 第二步：创建一个 `interface`

以高德地图 API 为例：

```java
package com.yoursite.client;

import com.dtflys.forest.annotation.Get;
import java.util.Map;

public interface AmapClient {

    /**
     * @Get 代表该方法专做 GET 请求
     * URL 中的 {0} 代表引用第一个参数，{1} 引用第二个参数
     */
    @Get("http://ditu.amap.com/service/regeo?longitude={0}&latitude={1}")
    Map getLocation(String longitude, String latitude);
}
```

### 第三步：扫描接口

在 Spring Boot 配置类或启动类上加上 `@ForestScan` 注解，并在 `basePackages` 中填写远程接口所在包名：

```java
@SpringBootApplication
@ForestScan(basePackages = "com.yoursite.client")
public class MyApplication {
    public static void main(String[] args) {
        SpringApplication.run(MyApplication.class, args);
    }
}
```

### 第四步：注入并调用接口

```java
@Autowired
private AmapClient amapClient;

// 调用接口
Map result = amapClient.getLocation("121.475078", "31.223577");
System.out.println(result);
```

---

## 常见用法示例

### 发送 JSON 数据

```java
/**
 * 将对象参数解析为 JSON 字符串，放在请求 Body 中传输
 */
@Post("/register")
String registerUser(@JSONBody MyUser user);

/**
 * 将 Map 类型参数解析为 JSON 字符串，放在请求 Body 中传输
 */
@Post("/test/json")
String postJsonMap(@JSONBody Map mapObj);

/**
 * 直接传入一个 JSON 字符串，放在请求 Body 中传输
 */
@Post("/test/json")
String postJsonText(@JSONBody String jsonText);
```

### 发送 XML 数据

```java
/**
 * 将通过 JAXB / Jakarta XML 注解修饰的对象解析为 XML 字符串并放入 Body
 */
@Post("/message")
String sendXmlMessage(@XMLBody MyMessage message);

/**
 * 直接传入 XML 字符串并放入 Body
 */
@Post("/test/xml")
String postXmlBodyString(@XMLBody String xml);
```

### 发送 Protobuf 数据

```java
/**
 * ProtobufProto.MyMessage 为 Protobuf 生成的数据类
 * 注：需额外引入 com.google.protobuf:protobuf-java 依赖
 */
@Post(url = "/message", contentType = "application/octet-stream")
String sendProtobufMessage(@ProtobufBody ProtobufProto.MyMessage message);
```

### 文件上传与多文件批量上传

```java
/**
 * 用 @DataFile 修饰要上传的文件，OnProgress 用于监听上传进度
 */
@Post("/upload")
Map upload(@DataFile("file") String filePath, OnProgress onProgress);

/**
 * 上传 Map 包装的文件列表，{_key} 代表 Map 每次迭代的键值
 */
@Post("/upload")
ForestRequest<Map> uploadByteArrayMap(@DataFile(value = "file", fileName = "{_key}") Map<String, byte[]> byteArrayMap);

/**
 * 上传 List 包装的文件列表，{_index} 代表从 0 开始的迭代索引
 */
@Post("/upload")
ForestRequest<Map> uploadByteArrayList(@DataFile(value = "file", fileName = "test-img-{_index}.jpg") List<byte[]> byteArrayList);
```

通过 Lambda 监听上传进度：

```java
Map result = myClient.upload("/path/to/demo.jpg", progress -> {
    System.out.println("progress: " + Math.round(progress.getRate() * 100) + "%");
    if (progress.isDone()) {
        System.out.println("Upload Completed!");
    }
});
```

### 文件下载

```java
/**
 * dir 属性表示下载目标目录，OnProgress 为下载进度回调
 */
@Get("http://localhost:8080/images/xxx.jpg")
@DownloadFile(dir = "{0}")
File downloadFile(String dir, OnProgress onProgress);
```

```java
File file = myClient.downloadFile("/path/to/download", progress -> {
    System.out.println("progress: " + Math.round(progress.getRate() * 100) + "%");
    if (progress.isDone()) {
        System.out.println("Download Completed!");
    }
});
```

### 基本签名验证与 OAuth 2.0

```java
// Basic Auth
@Post("/hello/user?username={username}")
@BasicAuth(username = "{username}", password = "bar")
String send(@DataVariable("username") String username);

// OAuth 2.0
@OAuth2(
        tokenUri = "/auth/oauth/token",
        clientId = "password",
        clientSecret = "xxxxx-yyyyy-zzzzz",
        grantType = OAuth2.GrantType.PASSWORD,
        scope = "any",
        username = "root",
        password = "xxxxxx"
)
@Get("/test/data")
String getData();
```

### 自定义注解

Forest 允许根据业务需要自定义注解并绑定生命周期处理器：

```java
@Documented
@MethodLifeCycle(MyAuthLifeCycle.class)
@RequestAttributes
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.TYPE, ElementType.METHOD})
public @interface MyAuth {
    String username();
    String password();
}
```

```java
public class MyAuthLifeCycle implements MethodAnnotationLifeCycle<MyAuth, Object> {

    @Override
    public void onInvokeMethod(ForestRequest request, ForestMethod method, Object[] args) {
        System.out.println("Invoke Method '" + method.getMethodName() + "'");
    }

    @Override
    public boolean beforeExecute(ForestRequest request) {
        String username = (String) getAttribute(request, "username");
        String password = (String) getAttribute(request, "password");
        String basic = "MyAuth " + Base64Utils.encode("{" + username + ":" + password + "}");
        request.addHeader("MyAuthorization", basic);
        return true;
    }

    @Override
    public void onMethodInitialized(ForestMethod method, MyAuth annotation) {
        System.out.println("Method '" + method.getMethodName() + "' Initialized");
    }
}
```

```java
@Get("/hello/user?username={username}")
@MyAuth(username = "{username}", password = "bar")
String send(@DataVariable("username") String username);
```

### 编程式请求

```java
// GET 请求
String html = Forest.get("https://example.com").execute(String.class);

// POST JSON 请求
String result = Forest.post("/user/register")
        .contentType("application/json")
        .addBody("username", "forest")
        .addBody("password", "12345678")
        .execute(String.class);

// POST 原始文本 Body（跳过模板变量解析，v1.8.1+ 新增）
String rawResp = Forest.post("/webhook")
        .contentType("application/json")
        .addRawBody("{\"payload\":\"${raw}\"}")
        .execute(String.class);
```

---

## 本地构建与测试

由于仓库包含面向 JDK 17 的模块（`forest-spring-boot3-starter`、`forest-jakarta-xml`），完整构建需要 **JDK 17+** 与 **Maven 3.8+**。

```bash
# 全量编译并安装到本地仓库
mvn -B -ntp clean install -DskipTests

# 运行 forest-core 离线全量测试（默认自动排除 @Category(OnlineTest.class) 公网用例）
mvn -B -ntp test -pl forest-core -DskipTests=false

# 运行核心快测子集（后端契约 / SSE 边界 / 并发安全 / 近期回归）
mvn -B -ntp test -pl forest-core -DskipTests=false -Dtest="TestBackendContract,TestSSEProtocolEdgeCases,TestConcurrencySafety,TestRelease181Fixes,TestChineseFilenameUpload"

# 运行生态模块离线测试（与 GitHub Actions CI 保持一致）
mvn -B -ntp test -pl forest-jaxb,forest-jakarta-xml -DskipTests=false
mvn -B -ntp test -pl forest-reactor -DskipTests=false -Dtest="MonoTest"
mvn -B -ntp test -pl forest-test/forest-spring-boot3-test -DskipTests=false
mvn -B -ntp test -pl forest-solon-plugin -DskipTests=false
```

---

## 参与贡献

无论您是遇到兼容性问题、发现了 Bug，还是想协助适配 Spring Boot 4 与新特性，都非常欢迎参与共建：

1. **提 Issue**：前往 [GitHub Issues](https://github.com/CodingOX/forest/issues) 反馈问题或查看 [Milestones](https://github.com/CodingOX/forest/milestones) 中待推进的任务。
2. **Fork 并新建分支**：从 `main` 分支切出特性或修复分支（如 `feat/spring-boot4-starter` 或 `fix/upload-chinese-filename`）。
3. **编写代码与测试**：请尽量为修复或新特性补充可离线运行的单元测试（推荐使用 `MockWebServer`），并在本地跑通回归测试。欢迎使用 AI 辅助开发，但请务必自行通读并理解您提交的变更。
4. **提交 Pull Request**：向 `CodingOX/forest` 的 `main` 分支发起 PR，并在描述中关联对应 Issue（如 `Fixes #3`）。
5. **CI 与人工 Review**：所有 PR 都会经过 GitHub Actions 自动构建测试以及维护者的人工 Review 后合入 `main`，并随后续版本发布至 Maven Central。

---

## 致谢与开源协议

- **致谢原作者**：衷心感谢 Forest 原作者 **公子骏（Jun Gong）** 及 [`dromara/forest`](https://github.com/dromara/forest) 社区打下的优秀基础与长期贡献。
- **开源协议**：本项目沿用原仓库的 **MIT License**，完整协议文本及原始版权声明（`Copyright (c) 2016 Jun Gong`）详见 [LICENSE](LICENSE)。
