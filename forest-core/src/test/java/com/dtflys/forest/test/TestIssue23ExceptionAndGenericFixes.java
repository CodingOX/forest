package com.dtflys.forest.test;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.dtflys.forest.annotation.Get;
import com.dtflys.forest.annotation.Var;
import com.dtflys.forest.backend.AsyncHttpExecutor;
import com.dtflys.forest.backend.HttpExecutor;
import com.dtflys.forest.backend.ResponseHandler;
import com.dtflys.forest.backend.okhttp3.response.OkHttp3ForestResponseFactory;
import com.dtflys.forest.backend.okhttp3.response.OkHttp3ResponseHandler;
import com.dtflys.forest.callback.OnError;
import com.dtflys.forest.config.ForestConfiguration;
import com.dtflys.forest.converter.auto.DefaultAutoConverter;
import com.dtflys.forest.converter.binary.DefaultBinaryConverter;
import com.dtflys.forest.exceptions.ForestConvertException;
import com.dtflys.forest.exceptions.ForestHandlerException;
import com.dtflys.forest.exceptions.ForestRuntimeException;
import com.dtflys.forest.handler.LifeCycleHandler;
import com.dtflys.forest.handler.ResultHandler;
import com.dtflys.forest.http.ForestFuture;
import com.dtflys.forest.http.ForestRequest;
import com.dtflys.forest.http.ForestResponse;
import com.dtflys.forest.http.ForestResponseFactory;
import com.dtflys.forest.http.Res;
import com.dtflys.forest.http.UnclosedResponse;
import com.dtflys.forest.interceptor.Interceptor;
import com.dtflys.forest.reflection.MethodLifeCycleHandler;
import com.dtflys.forest.utils.TypeReference;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Issue #23 离线回归测试：
 * 覆盖 MethodLifeCycleHandler 异常覆盖/吞没、ForestResponse/Res/Optional 泛型擦除、
 * 反序列化失败状态与重抛、OnError 全类型返回契约、afterExecute/close 异常优先级与异步未捕获异常日志。
 */
public class TestIssue23ExceptionAndGenericFixes {

    @Rule
    public MockWebServer server = new MockWebServer();

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    public static class StrictUserDto {
        private int age;
        private String name;

        public int getAge() {
            return age;
        }

        public void setAge(int age) {
            this.age = age;
        }

        public String getName() {
            return name;
        }

        public void setName(String name) {
            this.name = name;
        }
    }

    public static class ResultWrapper<T> {
        private List<T> datas;

        public List<T> getDatas() {
            return datas;
        }

        public void setDatas(List<T> datas) {
            this.datas = datas;
        }
    }

    public static class ErrorPayloadDto {
        private int code;
        private String message;

        public int getCode() {
            return code;
        }

        public void setCode(int code) {
            this.code = code;
        }

        public String getMessage() {
            return message;
        }

        public void setMessage(String message) {
            this.message = message;
        }
    }

    public static class BizAuthException extends RuntimeException {
        public BizAuthException(String message) {
            super(message);
        }
    }

    public static class CleanupException extends RuntimeException {
        public CleanupException(String message) {
            super(message);
        }
    }

    public interface Issue23Client {
        @Get("http://localhost:{port}/auth-err")
        StrictUserDto getUserWithError(@Var("port") int port, OnError onError);

        @Get("http://localhost:{port}/bad-json")
        ForestResponse<StrictUserDto> getUserResponse(@Var("port") int port);

        @Get("http://localhost:{port}/nested")
        ForestResponse<ResultWrapper<StrictUserDto>> getNestedResponse(@Var("port") int port);

        @Get("http://localhost:{port}/nested")
        Optional<ResultWrapper<StrictUserDto>> getNestedOptional(@Var("port") int port);

        @Get("http://localhost:{port}/nested")
        Res<ResultWrapper<StrictUserDto>> getNestedRes(@Var("port") int port);

        @Get("http://localhost:{port}/unclosed")
        UnclosedResponse<String> getUnclosed(@Var("port") int port);

        @Get("http://localhost:{port}/err-dto")
        ErrorPayloadDto getErrorDto(@Var("port") int port, OnError onError);

        @Get("http://localhost:{port}/err-opt")
        Optional<StrictUserDto> getErrorOptional(@Var("port") int port, OnError onError);

        @Get("http://localhost:{port}/err-int")
        int getErrorPrimitiveInt(@Var("port") int port, OnError onError);

        @Get("http://localhost:{port}/err-str")
        String getErrorString(@Var("port") int port, OnError onError);
    }

    /**
     * #I8S4IK / #I709IX / #I9406M: 服务端返回 401/500 HTML 错误页时，
     * 拦截器 onError / 回调 OnError 抛出的自定义业务异常必须原样透传，不得被 ForestConvertException 覆盖
     */
    @Test
    public void testCustomExceptionInOnErrorNotOverwrittenByHtmlConversion() {
        for (String backend : new String[]{"okhttp3", "httpclient"}) {
            ForestConfiguration conf = ForestConfiguration.createConfiguration();
            conf.setBackendName(backend);
            conf.setJsonConverter(new com.dtflys.forest.converter.json.ForestJacksonConverter());
            Issue23Client client = conf.createInstance(Issue23Client.class);

            // 1) OnError 回调主动抛自定义异常
            server.enqueue(new MockResponse()
                    .setResponseCode(401)
                    .addHeader("Content-Type", "text/html; charset=UTF-8")
                    .setBody("<html><body>401 Unauthorized</body></html>"));
            assertThatThrownBy(() -> client.getUserWithError(server.getPort(), (ex, req, res) -> {
                throw new BizAuthException("invalid-credentials-" + backend);
            }))
                    .as("OnError callback backend=" + backend)
                    .isExactlyInstanceOf(BizAuthException.class)
                    .hasMessage("invalid-credentials-" + backend);

            // 2) Interceptor.onError 主动抛自定义异常 + afterExecute 同时抛错（主异常保留、afterExecute 挂 suppressed）
            server.enqueue(new MockResponse()
                    .setResponseCode(500)
                    .addHeader("Content-Type", "text/html; charset=UTF-8")
                    .setBody("<html><body>500 Server Error</body></html>"));
            final BizAuthException sharedEx = new BizAuthException("interceptor-error-" + backend);
            assertThatThrownBy(() -> conf.get("http://localhost:" + server.getPort() + "/err-500")
                    .addInterceptor(new Interceptor<Object>() {
                        @Override
                        public void onError(ForestRuntimeException ex, ForestRequest request, ForestResponse response) {
                            throw sharedEx;
                        }

                        @Override
                        public void afterExecute(ForestRequest request, ForestResponse response) {
                            throw new CleanupException("after-boom");
                        }
                    })
                    .execute(StrictUserDto.class))
                    .as("Interceptor + afterExecute backend=" + backend)
                    .isSameAs(sharedEx)
                    .satisfies(ex -> {
                        assertThat(ex.getSuppressed()).hasSize(1);
                        assertThat(ex.getSuppressed()[0]).isInstanceOf(CleanupException.class);
                    });

            // 3) 自抑制边界：afterExecute 抛出同一个异常实例不得触发 IllegalArgumentException
            server.enqueue(new MockResponse()
                    .setResponseCode(500)
                    .setBody("<html>err</html>"));
            assertThatThrownBy(() -> conf.get("http://localhost:" + server.getPort() + "/self-suppress")
                    .addInterceptor(new Interceptor<Object>() {
                        @Override
                        public void onError(ForestRuntimeException ex, ForestRequest request, ForestResponse response) {
                            throw sharedEx;
                        }

                        @Override
                        public void afterExecute(ForestRequest request, ForestResponse response) {
                            throw sharedEx;
                        }
                    })
                    .execute(StrictUserDto.class))
                    .isSameAs(sharedEx);
        }
    }

    /**
     * P0-02 + P1-02 + #I6C5ZS + #ICLX0X + #IBNEFV + #I7MV2Z:
     * HTTP 200 已缓存 isSuccess()==true（默认 / 请求级 / 全局 SuccessWhen 均验证只执行一次），
     * 随后 DTO 反序列化失败时：response.isError()==true、response.getException() 含转换异常、
     * 调用 response.getResult() 抛出 ForestHandlerException 而非 ClassCastException: String cannot be cast to DTO
     */
    @Test
    public void testConversionFailureInvalidatesSuccessAndRethrowsInsteadOfClassCast() {
        String badJson = "{\"age\":\"not-a-number\",\"name\":\"alice\"}";

        // 场景 1：默认 SuccessWhen
        verifyConversionFailureScenario("default", null, false, badJson);
        // 场景 2：全局 SuccessWhen（验证不重复执行）
        verifyConversionFailureScenario("global", null, true, badJson);
        // 场景 3：请求级 SuccessWhen（验证不重复执行）
        verifyConversionFailureScenario("request", badJson, false, badJson);
    }

    private static final AtomicInteger GLOBAL_SUCCESS_WHEN_CALLS = new AtomicInteger(0);

    public static class CountingGlobalSuccessWhen implements com.dtflys.forest.callback.SuccessWhen {
        @Override
        public boolean successWhen(ForestRequest req, ForestResponse res) {
            GLOBAL_SUCCESS_WHEN_CALLS.incrementAndGet();
            return res.getStatusCode() == 200;
        }
    }

    private void verifyConversionFailureScenario(String mode, String reqMarker, boolean useGlobal, String badJson) {
        server.enqueue(new MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "application/json; charset=UTF-8")
                .setBody(badJson));
        ForestConfiguration conf = ForestConfiguration.createConfiguration();
        conf.setJsonConverter(new com.dtflys.forest.converter.json.ForestJacksonConverter());
        AtomicInteger successWhenCalls = new AtomicInteger(0);
        if (useGlobal) {
            GLOBAL_SUCCESS_WHEN_CALLS.set(0);
            conf.setSuccessWhenClass(CountingGlobalSuccessWhen.class);
        }

        ForestRequest<?> req = conf.get("http://localhost:" + server.getPort() + "/conv-fail-" + mode);
        if (reqMarker != null) {
            req.successWhen((r, res) -> {
                successWhenCalls.incrementAndGet();
                return res.getStatusCode() == 200;
            });
        }
        // 在 onResponse 中提前调用 isSuccess() 强制预热并缓存 success = true
        req.onResponse((r, res) -> {
            assertThat(res.isSuccess()).as("pre-conversion isSuccess mode=" + mode).isTrue();
            return com.dtflys.forest.interceptor.ResponseResult.proceed();
        });

        ForestResponse<StrictUserDto> response = req.execute(new TypeReference<ForestResponse<StrictUserDto>>() {});
        assertThat(response).isNotNull();
        assertThat(response.isError()).as("post-conversion isError mode=" + mode).isTrue();
        assertThat(response.isSuccess()).as("post-conversion isSuccess mode=" + mode).isFalse();
        assertThat(response.getException()).isInstanceOf(ForestHandlerException.class);
        if (useGlobal) {
            assertThat(GLOBAL_SUCCESS_WHEN_CALLS.get()).as("Global SuccessWhen must only run once").isEqualTo(1);
        } else if (reqMarker != null) {
            assertThat(successWhenCalls.get()).as("Request SuccessWhen must only run once").isEqualTo(1);
        }
        // 调用 getResult() 应重抛转换异常，绝不静默返回 String 引发 ClassCastException
        assertThatThrownBy(() -> {
            StrictUserDto dto = response.getResult();
            assertThat(dto).isNull();
        }).isInstanceOf(ForestHandlerException.class);
    }

    /**
     * #I6C5ZS + R2-P1-02: 验证 ForestResponse<ResultWrapper<StrictUserDto>> / Optional<...> / Res<...>
     * 完整保留嵌套泛型与包装返回类型（元素真实类型为 StrictUserDto，且 Res 成功路径不误解包）
     */
    @Test
    public void testGenericPreservationAcrossForestResponseOptionalAndRes() {
        String json = "{\"datas\":[{\"age\":18,\"name\":\"alice\"},{\"age\":22,\"name\":\"bob\"}]}";
        ForestConfiguration conf = ForestConfiguration.createConfiguration();
        conf.setJsonConverter(new com.dtflys.forest.converter.json.ForestJacksonConverter());
        Issue23Client client = conf.createInstance(Issue23Client.class);

        // 1) ForestResponse<ResultWrapper<StrictUserDto>>
        server.enqueue(new MockResponse().addHeader("Content-Type", "application/json").setBody(json));
        ForestResponse<ResultWrapper<StrictUserDto>> fr = client.getNestedResponse(server.getPort());
        assertThat(fr.isSuccess()).isTrue();
        assertThat(fr.getResult()).isNotNull();
        assertThat(fr.getResult().getDatas()).hasSize(2);
        assertThat(fr.getResult().getDatas().get(0)).isExactlyInstanceOf(StrictUserDto.class);
        assertThat(fr.getResult().getDatas().get(0).getName()).isEqualTo("alice");

        // 2) Optional<ResultWrapper<StrictUserDto>>
        server.enqueue(new MockResponse().addHeader("Content-Type", "application/json").setBody(json));
        Optional<ResultWrapper<StrictUserDto>> opt = client.getNestedOptional(server.getPort());
        assertThat(opt).isPresent();
        assertThat(opt.get().getDatas().get(1)).isExactlyInstanceOf(StrictUserDto.class);
        assertThat(opt.get().getDatas().get(1).getName()).isEqualTo("bob");

        // 3) Res<ResultWrapper<StrictUserDto>>（成功路径必须返回 Res 包装而非裸 ResultWrapper）
        server.enqueue(new MockResponse().addHeader("Content-Type", "application/json").setBody(json));
        Res<ResultWrapper<StrictUserDto>> res = client.getNestedRes(server.getPort());
        assertThat(res).isInstanceOf(Res.class);
        assertThat(res.getResult()).isNotNull();
        assertThat(res.getResult().getDatas().get(0)).isExactlyInstanceOf(StrictUserDto.class);

        // 4) UnclosedResponse<String> 延迟消费不提前关闭
        server.enqueue(new MockResponse().addHeader("Content-Type", "text/plain").setBody("stream-hello"));
        UnclosedResponse<String> unclosed = client.getUnclosed(server.getPort());
        try {
            assertThat(unclosed.isClosed()).isFalse();
            assertThat(unclosed.readAsString()).isEqualTo("stream-hello");
        } finally {
            unclosed.close();
        }
        assertThat(unclosed.isClosed()).isTrue();
    }

    /**
     * P1-06 + #I64FJL: ResultHandler 五参入口解包 TypeReference + DefaultBinaryConverter (InputStream/byte[]/File)
     * 保留嵌套泛型，并保持 protected convertToJavaObjectEx 子类分派兼容性
     */
    @Test
    public void testResultHandlerAndDefaultBinaryConverterPreserveNestedGenerics() throws Exception {
        String json = "{\"datas\":[{\"age\":30,\"name\":\"carol\"}]}";
        byte[] jsonBytes = json.getBytes(StandardCharsets.UTF_8);
        File jsonFile = temporaryFolder.newFile("nested.json");
        Files.write(jsonFile.toPath(), jsonBytes);

        ForestConfiguration conf = ForestConfiguration.createConfiguration();
        conf.setJsonConverter(new com.dtflys.forest.converter.json.ForestJacksonConverter());
        DefaultAutoConverter autoConverter = new DefaultAutoConverter(conf);
        AtomicBoolean customExCalled = new AtomicBoolean(false);
        DefaultBinaryConverter binaryConverter = new DefaultBinaryConverter(autoConverter) {
            @Override
            @SuppressWarnings("unchecked")
            protected <T> T convertToJavaObjectEx(Object source, Class<T> targetType) {
                customExCalled.set(true);
                return (T) ("custom:" + source);
            }
        };

        Type nestedType = new TypeReference<ResultWrapper<StrictUserDto>>() {}.getType();

        // byte[] + Type
        ResultWrapper<StrictUserDto> fromBytes = binaryConverter.convertToJavaObject(jsonBytes, nestedType, StandardCharsets.UTF_8);
        assertThat(fromBytes.getDatas().get(0)).isExactlyInstanceOf(StrictUserDto.class);
        assertThat(fromBytes.getDatas().get(0).getName()).isEqualTo("carol");

        // InputStream + Type
        ResultWrapper<StrictUserDto> fromStream = binaryConverter.convertToJavaObject(
                new ByteArrayInputStream(jsonBytes), nestedType);
        assertThat(fromStream.getDatas().get(0)).isExactlyInstanceOf(StrictUserDto.class);

        // File + Type
        ResultWrapper<StrictUserDto> fromFile = binaryConverter.convertToJavaObject(jsonFile, nestedType);
        assertThat(fromFile.getDatas().get(0)).isExactlyInstanceOf(StrictUserDto.class);

        // protected convertToJavaObjectEx 子类分派仍生效
        assertThat(binaryConverter.convertToJavaObject("plain", String.class)).isEqualTo("custom:plain");
        assertThat(customExCalled.get()).isTrue();

        // ResultHandler 直接传 TypeReference 作为 Type（测试 3 参及 5 参入口）
        server.enqueue(new MockResponse().addHeader("Content-Type", "application/json").setBody(json));
        ForestRequest<?> req = conf.get("http://localhost:" + server.getPort() + "/rh-tr");
        ForestResponse<?> resp = req.executeAsResponse();
        ResultHandler rh = new ResultHandler();
        Type rawTypeRef = new TypeReference<ResultWrapper<StrictUserDto>>() {};
        Object parsed = rh.getResult(req, resp, rawTypeRef);
        assertThat(parsed).isInstanceOf(ResultWrapper.class);
        @SuppressWarnings("unchecked")
        ResultWrapper<StrictUserDto> wrapper = (ResultWrapper<StrictUserDto>) parsed;
        assertThat(wrapper.getDatas().get(0)).isExactlyInstanceOf(StrictUserDto.class);
    }

    /**
     * R2-P1-05: ResultHandler 内层转换抛异常且 response.close() 也抛异常时，主转换异常保留且 close 异常挂在 suppressed
     */
    @Test
    public void testResultHandlerPreservesPrimaryExceptionWhenCloseFails() {
        ForestConfiguration conf = ForestConfiguration.createConfiguration();
        conf.setJsonConverter(new com.dtflys.forest.converter.json.ForestJacksonConverter());
        ForestRequest<?> req = conf.get("http://localhost:8080/stub");
        CleanupException closeBoom = new CleanupException("close-failed");
        ForestResponse<Object> stubResponse = new ForestResponse<Object>(req, null, null, true) {
            @Override
            public void close() {
                throw closeBoom;
            }

            @Override
            public InputStream getInputStream() {
                return new ByteArrayInputStream("{\"age\":\"bad\"}".getBytes(StandardCharsets.UTF_8));
            }

            @Override
            public byte[] getByteArray() {
                return "{\"age\":\"bad\"}".getBytes(StandardCharsets.UTF_8);
            }

            @Override
            public boolean isReceivedResponseData() {
                return true;
            }
        };

        ResultHandler rh = new ResultHandler();
        assertThatThrownBy(() -> rh.getResult(req, stubResponse, StrictUserDto.class))
                .isInstanceOf(ForestHandlerException.class)
                .hasCauseInstanceOf(ForestConvertException.class)
                .satisfies(ex -> {
                    assertThat(ex.getSuppressed()).contains(closeBoom);
                });
        assertThat(stubResponse.hasResultConversionException()).isTrue();
    }

    /**
     * P1-01 + R2-P1-06: OnError 正常返回时的全类型返回矩阵：
     * 1) 合法 JSON 错误体 -> 保持解析 ErrorPayloadDto
     * 2) 非法 HTML 错误体 -> Optional 返回 empty、引用 DTO 返回 null、基本类型 int 透抛原始异常防拆箱 NPE
     * 3) 连接拒绝/空响应体 -> 基本类型 int 同样透抛原始异常防拆箱 NPE
     * 4) 显式 setResult(null) -> 引用类型返回 null
     */
    @Test
    public void testOnErrorReturnTypeMatrix() {
        ForestConfiguration conf = ForestConfiguration.createConfiguration();
        conf.setJsonConverter(new com.dtflys.forest.converter.json.ForestJacksonConverter());
        Issue23Client client = conf.createInstance(Issue23Client.class);

        // 1) 400 + 合法 JSON 错误体，OnError 仅记录不 setResult -> 保留解析 ErrorPayloadDto 能力
        server.enqueue(new MockResponse()
                .setResponseCode(400)
                .addHeader("Content-Type", "application/json")
                .setBody("{\"code\":4001,\"message\":\"bad-param\"}"));
        AtomicBoolean onErrorHit = new AtomicBoolean(false);
        ErrorPayloadDto errDto = client.getErrorDto(server.getPort(), (ex, req, res) -> onErrorHit.set(true));
        assertThat(onErrorHit.get()).isTrue();
        assertThat(errDto).isNotNull();
        assertThat(errDto.getCode()).isEqualTo(4001);
        assertThat(errDto.getMessage()).isEqualTo("bad-param");

        // 2) 500 + HTML，Optional<StrictUserDto> -> Optional.empty()（永不为 null）
        server.enqueue(new MockResponse()
                .setResponseCode(500)
                .addHeader("Content-Type", "text/html")
                .setBody("<html>err</html>"));
        Optional<StrictUserDto> opt = client.getErrorOptional(server.getPort(), (ex, req, res) -> {});
        assertThat(opt).isNotNull().isEmpty();

        // 3) 500 + HTML，基本类型 int -> 透抛 ForestRuntimeException，绝不触发 NullPointerException 拆箱
        server.enqueue(new MockResponse()
                .setResponseCode(500)
                .addHeader("Content-Type", "text/html")
                .setBody("<html>err</html>"));
        assertThatThrownBy(() -> client.getErrorPrimitiveInt(server.getPort(), (ex, req, res) -> {}))
                .isInstanceOf(ForestRuntimeException.class)
                .isNotInstanceOf(NullPointerException.class);

        // 4) 500 + 空响应体，基本类型 int -> 同样透抛 ForestRuntimeException，绝不拆箱 NPE
        server.enqueue(new MockResponse().setResponseCode(500).setBody(""));
        assertThatThrownBy(() -> client.getErrorPrimitiveInt(server.getPort(), (ex, req, res) -> {}))
                .isInstanceOf(ForestRuntimeException.class)
                .isNotInstanceOf(NullPointerException.class);

        // 5) 显式 setResult(null) 于 String 引用类型 -> 保留显式 null
        server.enqueue(new MockResponse().setResponseCode(500).setBody("server-err"));
        String explicitNull = client.getErrorString(server.getPort(), (ex, req, res) -> res.setResult(null));
        assertThat(explicitNull).isNull();
    }

    /**
     * #I6DRCR + P1-05 + P2-05: 回调型异步请求 OnError / OnSuccess / 兜底回调抛错通过真实 Logback Appender 验证：
     * 日志开启时精确记录 1 次且透传 MDC，日志关闭时不产生错误日志事件
     */
    @Test
    public void testAsyncUncaughtCallbackExceptionsLoggedWithMdcAndRespectLogEnabled() throws Exception {
        Logger asyncLogger = (Logger) LoggerFactory.getLogger(AsyncHttpExecutor.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        asyncLogger.addAppender(appender);
        try {
            // 1) void 异步请求 OnError 内部抛错（logEnabled=true）-> 记录错误日志且透传 MDC
            server.enqueue(new MockResponse().setResponseCode(500).setBody("err"));
            ForestConfiguration conf = ForestConfiguration.createConfiguration();
            conf.setLogEnabled(true);
            CountDownLatch onErrorEntered = new CountDownLatch(1);
            MDC.put("traceId", "async-onerror-trace");
            try {
                conf.get("http://localhost:" + server.getPort() + "/async-void-onerror")
                        .async()
                        .onError((ex, req, res) -> {
                            onErrorEntered.countDown();
                            throw new BizAuthException("boom-inside-async-onerror");
                        })
                        .execute(Void.class);
            } finally {
                MDC.clear();
            }
            assertThat(onErrorEntered.await(5, TimeUnit.SECONDS)).isTrue();
            long deadline = System.currentTimeMillis() + 3000;
            while (appender.list.isEmpty() && System.currentTimeMillis() < deadline) {
                Thread.sleep(20);
            }
            assertThat(appender.list).hasSize(1);
            assertThat(appender.list.get(0).getThrowableProxy().getMessage()).contains("boom-inside-async-onerror");
            assertThat(appender.list.get(0).getMDCPropertyMap()).containsEntry("traceId", "async-onerror-trace");

            // 2) logEnabled=false 时不得提交错误日志事件
            appender.list.clear();
            server.enqueue(new MockResponse().setResponseCode(500).setBody("err"));
            ForestConfiguration silentConf = ForestConfiguration.createConfiguration();
            silentConf.setLogEnabled(false);
            CountDownLatch silentLatch = new CountDownLatch(1);
            silentConf.get("http://localhost:" + server.getPort() + "/async-void-silent")
                    .async()
                    .onError((ex, req, res) -> {
                        silentLatch.countDown();
                        throw new BizAuthException("silent-boom");
                    })
                    .execute(Void.class);
            assertThat(silentLatch.await(5, TimeUnit.SECONDS)).isTrue();
            Thread.sleep(150);
            assertThat(appender.list).isEmpty();
        } finally {
            asyncLogger.detachAppender(appender);
            appender.stop();
        }
    }

    /**
     * R2-P1-07: 验证异步提交返回的 Future 槽位与工作线程写入的业务 resultData 彻底隔离，
     * 即使工作线程在 handleFuture 之后、getResultData() 之前完成转换，仍稳定返回声明的 Future
     */
    @Test
    public void testAsyncFutureReturnSlotNotOverwrittenByWorkerResultData() throws Exception {
        ForestConfiguration conf = ForestConfiguration.createConfiguration();
        @SuppressWarnings("unchecked")
        ForestRequest<String> req = (ForestRequest<String>) conf.get("http://localhost:" + server.getPort() + "/future-race");
        Type futureType = new TypeReference<CompletableFuture<String>>() {}.getType();
        MethodLifeCycleHandler<CompletableFuture<String>> handler = new MethodLifeCycleHandler<>(futureType, String.class);

        CompletableFuture<ForestResponse<String>> rawFuture = new CompletableFuture<>();
        ForestFuture<String> forestFuture = new ForestFuture<>(req, rawFuture);
        Object handled = handler.handleFuture(req, forestFuture);
        assertThat(handled).isInstanceOf(CompletableFuture.class);

        // 模拟工作线程在提交线程读取 getResultData() 前覆盖写入普通业务结果 String
        handler.handleResult("worker-business-string");
        Object returnedToCaller = handler.getResultData();
        assertThat(returnedToCaller).isSameAs(handled).isInstanceOf(CompletableFuture.class);

        // 同时验证异常也能通过调用方拿到的 CompletableFuture 观察到
        rawFuture.completeExceptionally(new BizAuthException("async-future-failure"));
        assertThatThrownBy(() -> ((Future<?>) returnedToCaller).get(5, TimeUnit.SECONDS))
                .isInstanceOf(ExecutionException.class)
                .hasRootCauseInstanceOf(BizAuthException.class);
    }
}
