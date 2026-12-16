package com.dtflys.forest.test;

import com.dtflys.forest.annotation.Address;
import com.dtflys.forest.annotation.BaseLifeCycle;
import com.dtflys.forest.annotation.BaseRequest;
import com.dtflys.forest.annotation.Get;
import com.dtflys.forest.annotation.MethodLifeCycle;
import com.dtflys.forest.annotation.OverrideAttribute;
import com.dtflys.forest.annotation.RequestAttributes;
import com.dtflys.forest.annotation.Var;
import com.dtflys.forest.config.ForestConfiguration;
import com.dtflys.forest.http.ForestRequest;
import com.dtflys.forest.lifecycles.BaseAnnotationLifeCycle;
import com.dtflys.forest.lifecycles.MethodAnnotationLifeCycle;
import com.dtflys.forest.proxy.InterfaceProxyHandler;
import com.dtflys.forest.reflection.ForestMethod;
import com.dtflys.forest.reflection.MetaRequest;
import com.dtflys.forest.ssl.SSLKeyStore;
import com.dtflys.forest.utils.ReflectUtils;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.IOException;
import java.lang.annotation.Annotation;
import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Issue #30 回归测试：
 * 1. 接口级组合注解递归扫描（@BaseRequest + keyStore + 自定义 @BaseLifeCycle 回调）
 * 2. @OverrideAttribute 覆盖 @BaseRequest（含 2 层嵌套、默认值跳过、0 值有效覆盖）、@Get（@AliasFor 同步）与 @Address（无需冗余 @RequestAttributes）
 * 3. 空默认串 @RequestAttributes 根注解（root 不丢失）与兄弟组合注解共享相同默认根注解不冲突
 * 4. 同接口优先级（父接口 -> 元注解 -> 直接注解）与多 @BaseRequest 非空增量合并
 * 5. 合成代理 Annotation 契约（equals/hashCode/toString/数组防御拷贝）、环状元注解防栈溢出、ReflectUtils 修正与基本类型/重载 setter
 */
public class TestIssue30ComposedAnnotationFixes {

    private static final List<String> RECORDED_BASE_TAGS = new CopyOnWriteArrayList<>();

    private MockWebServer server;
    private ForestConfiguration configuration;

    @Before
    public void setUp() throws IOException {
        RECORDED_BASE_TAGS.clear();
        server = new MockWebServer();
        server.start();
        configuration = ForestConfiguration.createConfiguration();
        configuration.setCacheEnabled(false);
        configuration.setMaxRetryCount(0);
        configuration.setVariableValue("port", server.getPort());
        SSLKeyStore fakeKeyStore = new SSLKeyStore("custom-ks", null, null, null, null, null, null);
        configuration.registerKeyStore(fakeKeyStore);
    }

    @After
    public void tearDown() throws IOException {
        if (server != null) {
            server.shutdown();
        }
    }

    // ==================== 自定义 @BaseLifeCycle 与组合注解 ====================

    public static class RecordingBaseLifeCycle implements BaseAnnotationLifeCycle<CustomBaseTag> {
        @Override
        public void onProxyHandlerInitialized(InterfaceProxyHandler interfaceProxyHandler, CustomBaseTag annotation) {
            RECORDED_BASE_TAGS.add(annotation.tag());
        }
    }

    @Documented
    @Retention(RetentionPolicy.RUNTIME)
    @Target({ElementType.TYPE, ElementType.ANNOTATION_TYPE})
    @BaseLifeCycle(RecordingBaseLifeCycle.class)
    public @interface CustomBaseTag {
        String tag() default "default-tag";
    }

    @Documented
    @Retention(RetentionPolicy.RUNTIME)
    @Target({ElementType.TYPE, ElementType.ANNOTATION_TYPE})
    @BaseRequest(
            baseURL = "http://127.0.0.1:${port}/inner",
            headers = {"X-Inner: inner-val"},
            timeout = 5000,
            keyStore = "custom-ks"
    )
    @CustomBaseTag(tag = "layer1-tag")
    public @interface Layer1Base {
        @OverrideAttribute("baseURL")
        String url() default "";

        @OverrideAttribute
        int readTimeout() default -1;

        @OverrideAttribute
        int timeout() default -1;

        @OverrideAttribute
        String[] headers() default {};

        @OverrideAttribute("tag")
        String customTag() default "";
    }

    @Documented
    @Retention(RetentionPolicy.RUNTIME)
    @Target({ElementType.TYPE, ElementType.ANNOTATION_TYPE})
    @Layer1Base(url = "http://127.0.0.1:${port}/mid", customTag = "layer2-mid")
    public @interface Layer2Base {
        @OverrideAttribute("baseURL")
        String outerUrl() default "";

        @OverrideAttribute("tag")
        String outerTag() default "";
    }

    @Layer2Base(outerUrl = "http://127.0.0.1:${port}/outer", outerTag = "layer2-outer")
    public interface TwoLevelComposedClient {
        @Get("/ping")
        ForestRequest<String> ping();
    }

    @Layer1Base(readTimeout = 0)
    public interface DefaultSkipAndZeroOverrideClient {
        @Get("/zero")
        ForestRequest<String> ping();
    }

    // ==================== 同接口直接 @BaseRequest 优先于后方组合注解 ====================

    @Documented
    @Retention(RetentionPolicy.RUNTIME)
    @Target({ElementType.TYPE, ElementType.ANNOTATION_TYPE})
    @BaseRequest(baseURL = "http://127.0.0.1:${port}/from-composed", contentType = "application/json")
    public @interface ComposedWithContentType {
    }

    @BaseRequest(baseURL = "http://127.0.0.1:${port}/from-direct")
    @ComposedWithContentType
    public interface DirectBeatsComposedClient {
        @Get("/check")
        ForestRequest<String> check();
    }

    // ==================== @OverrideAttribute 覆盖 @Get（含 @AliasFor 同步）与 @Address（无冗余 @RequestAttributes） ====================

    @Documented
    @Retention(RetentionPolicy.RUNTIME)
    @Target({ElementType.METHOD, ElementType.ANNOTATION_TYPE})
    @Get(url = "/old-path")
    public @interface CustomGet {
        @OverrideAttribute
        String value() default "";
    }

    @Documented
    @Retention(RetentionPolicy.RUNTIME)
    @Target({ElementType.TYPE, ElementType.METHOD, ElementType.ANNOTATION_TYPE})
    @Address(host = "192.0.2.1")
    public @interface CustomAddressNoReqAttrs {
        @OverrideAttribute("host")
        String value() default "";

        @OverrideAttribute
        String port() default "";
    }

    // ==================== 空默认串 @RequestAttributes 根注解（验证 root 不丢失） ====================

    public static class EmptyRootLifeCycle implements MethodAnnotationLifeCycle<EmptyRootAttr, Void> {
        @Override
        public void onMethodInitialized(ForestMethod method, EmptyRootAttr annotation) {
        }

        @Override
        public void onInvokeMethod(ForestRequest request, ForestMethod method, Object[] args) {
            String target = getAttributeAsString(request, "target");
            if (target != null) {
                request.addHeader("X-Target-Attr", target);
            }
        }
    }

    @Documented
    @Retention(RetentionPolicy.RUNTIME)
    @Target({ElementType.METHOD, ElementType.TYPE, ElementType.ANNOTATION_TYPE})
    @MethodLifeCycle(EmptyRootLifeCycle.class)
    @RequestAttributes
    public @interface EmptyRootAttr {
        String target() default "";
    }

    @Documented
    @Retention(RetentionPolicy.RUNTIME)
    @Target({ElementType.METHOD, ElementType.TYPE, ElementType.ANNOTATION_TYPE})
    @EmptyRootAttr
    public @interface ComposedEmptyRoot {
        @OverrideAttribute("target")
        String renamed() default "";
    }

    // ==================== 兄弟组合注解共享相同默认根注解（验证 List<ForestAnnotation> 不因 key 冲突丢失） ====================

    @Documented
    @Retention(RetentionPolicy.RUNTIME)
    @Target({ElementType.METHOD, ElementType.TYPE, ElementType.ANNOTATION_TYPE})
    @Address
    public @interface SiblingHost {
        @OverrideAttribute("host")
        String value();
    }

    @Documented
    @Retention(RetentionPolicy.RUNTIME)
    @Target({ElementType.METHOD, ElementType.TYPE, ElementType.ANNOTATION_TYPE})
    @Address
    public @interface SiblingPort {
        @OverrideAttribute("port")
        String value();
    }

    // ==================== 环状元注解（接口级 + 方法级） ====================

    @Retention(RetentionPolicy.RUNTIME)
    @Target({ElementType.TYPE, ElementType.METHOD, ElementType.ANNOTATION_TYPE})
    @CycleB
    public @interface CycleA {
    }

    @Retention(RetentionPolicy.RUNTIME)
    @Target({ElementType.TYPE, ElementType.METHOD, ElementType.ANNOTATION_TYPE})
    @CycleA
    public @interface CycleB {
    }

    @Retention(RetentionPolicy.RUNTIME)
    @Target({ElementType.TYPE, ElementType.METHOD, ElementType.ANNOTATION_TYPE})
    @SelfCycle
    public @interface SelfCycle {
    }

    @CycleA
    @SelfCycle
    @CustomAddressNoReqAttrs(value = "127.0.0.1", port = "${port}")
    public interface MethodFeaturesClient {
        @CustomGet("/aliased-new")
        @ComposedEmptyRoot(renamed = "renamed-ok")
        @CycleB
        @SelfCycle
        ForestRequest<String> testAliasAndEmptyRoot();
    }

    public interface SiblingAddressClient {
        @Get("/sibling")
        @SiblingHost("127.0.0.1")
        @SiblingPort("${port}")
        ForestRequest<String> testSibling();
    }

    // ==================== 测试用例 ====================

    @Test
    public void testTwoLevelComposedBaseRequestBaseLifeCycleAndKeyStore() throws Exception {
        server.enqueue(new MockResponse().setBody("pong"));
        TwoLevelComposedClient client = configuration.createInstance(TwoLevelComposedClient.class);

        // 验证自定义 @BaseLifeCycle 触发且外层 tag 覆盖内层
        assertThat(RECORDED_BASE_TAGS).containsExactly("layer2-outer");

        ForestRequest<String> req = client.ping();
        // 外层 outerUrl 覆盖中层与内层 baseURL；未传的 timeout(5000)、headers、keyStore 全部保留
        assertThat(req.getTimeout()).isEqualTo(5000);
        assertThat(req.getKeyStore()).isNotNull();
        assertThat(req.getKeyStore().getId()).isEqualTo("custom-ks");
        assertThat(req.executeAsString()).isEqualTo("pong");

        RecordedRequest recorded = server.takeRequest();
        assertThat(recorded.getPath()).isEqualTo("/outer/ping");
        assertThat(recorded.getHeader("X-Inner")).isEqualTo("inner-val");
    }

    @Test
    public void testDefaultSkipPreservesInnerAndZeroOverridesExplicitly() {
        DefaultSkipAndZeroOverrideClient client = configuration.createInstance(DefaultSkipAndZeroOverrideClient.class);
        ForestRequest<String> req = client.ping();
        // readTimeout=0 是显式非默认值（外层默认 -1），必须生效；未传的 timeout=-1 跳过覆盖保留内层 5000
        assertThat(req.getReadTimeout()).isEqualTo(0);
        assertThat(req.getTimeout()).isEqualTo(5000);
        assertThat(req.getUrl()).contains("/inner/zero");
    }

    @Test
    public void testDirectBaseRequestBeatsComposedAndMergesNonDefaultFields() {
        DirectBeatsComposedClient client = configuration.createInstance(DirectBeatsComposedClient.class);
        ForestRequest<String> req = client.check();
        // 同接口上直接 @BaseRequest 写在前面，但仍应胜过组合注解的 baseURL，同时保留组合注解设置的 contentType
        assertThat(req.getUrl()).contains("/from-direct/check");
        assertThat(req.getContentType()).isEqualTo("application/json");
    }

    @Test
    public void testAliasForSyncAddressWithoutRequestAttributesEmptyRootAndCycles() throws Exception {
        server.enqueue(new MockResponse().setBody("ok"));
        MethodFeaturesClient client = configuration.createInstance(MethodFeaturesClient.class);
        ForestRequest<String> req = client.testAliasAndEmptyRoot();
        assertThat(req.executeAsString()).isEqualTo("ok");

        RecordedRequest recorded = server.takeRequest();
        // @CustomGet("/aliased-new") 通过 @AliasFor 同步覆盖了内层 @Get(url="/old-path")
        assertThat(recorded.getPath()).isEqualTo("/aliased-new");
        // @ComposedEmptyRoot(renamed="renamed-ok") 覆盖全空默认串根注解 @EmptyRootAttr 的 target 属性
        assertThat(recorded.getHeader("X-Target-Attr")).isEqualTo("renamed-ok");
    }

    @Test
    public void testSiblingComposedAnnotationsWithSameDefaultRootAnnotation() throws Exception {
        server.enqueue(new MockResponse().setBody("sibling-ok"));
        SiblingAddressClient client = configuration.createInstance(SiblingAddressClient.class);
        ForestRequest<String> req = client.testSibling();
        assertThat(req.executeAsString()).isEqualTo("sibling-ok");
        RecordedRequest recorded = server.takeRequest();
        assertThat(recorded.getPath()).isEqualTo("/sibling");
    }

    @BaseRequest(baseURL = "http://expected", headers = {"A: 1"})
    private interface NativeSample {
    }

    @Layer1Base(url = "http://expected", headers = {"A: 1"})
    private interface ComposedSample {
    }

    @Test
    public void testSynthesizedAnnotationContractAndReflectUtilsFixes() throws Exception {
        // 1) 合成注解遵循 JDK Annotation 契约（equals 对称、hashCode 一致、toString 反映有效值、数组防御性克隆）
        BaseRequest nativeAnn = NativeSample.class.getAnnotation(BaseRequest.class);
        Layer1Base outer = ComposedSample.class.getAnnotation(Layer1Base.class);
        BaseRequest inner = Layer1Base.class.getAnnotation(BaseRequest.class);
        BaseRequest synthesized = ReflectUtils.synthesizeOverriddenAnnotation(
                inner, Collections.<Annotation>singletonList(outer));

        assertThat(synthesized.annotationType()).isEqualTo(BaseRequest.class);
        assertThat(synthesized.baseURL()).isEqualTo("http://expected");
        assertThat(synthesized.headers()).containsExactly("A: 1");
        assertThat(synthesized.toString()).contains("baseURL=http://expected");
        // 修改返回数组不得污染代理内部状态
        String[] hCopy = synthesized.headers();
        hCopy[0] = "MUTATED";
        assertThat(synthesized.headers()).containsExactly("A: 1");

        // 与属性不同的 nativeAnn（inner 带 timeout=5000 与 keyStore="custom-ks"，nativeAnn 默认 timeout=-1/keyStore=""）不相等且对称
        assertThat(synthesized.equals(nativeAnn)).isFalse();
        assertThat(nativeAnn.equals(synthesized)).isFalse();

        // 构造完全同属性代理验证与原生注解双向 equals 与相同 hashCode
        @BaseRequest(baseURL = "http://same", headers = {"H: 1"})
        class SameHolder {
        }
        BaseRequest sameNative = SameHolder.class.getAnnotation(BaseRequest.class);
        @BaseRequest(baseURL = "http://other", headers = {"H: 1"})
        class BaseHolder {
        }
        BaseRequest baseTarget = BaseHolder.class.getAnnotation(BaseRequest.class);
        @Layer1Base(url = "http://same")
        class OuterSameHolder {
        }
        BaseRequest sameProxy = ReflectUtils.synthesizeOverriddenAnnotation(
                baseTarget, Collections.<Annotation>singletonList(OuterSameHolder.class.getAnnotation(Layer1Base.class)));
        assertThat(sameProxy.equals(sameNative)).isTrue();
        assertThat(sameNative.equals(sameProxy)).isTrue();
        assertThat(sameProxy.hashCode()).isEqualTo(sameNative.hashCode());

        // 2) ReflectUtils.isForestAnnotation(Annotation) 覆盖 Base / Method / Param 三类注解
        assertThat(ReflectUtils.isForestAnnotation(nativeAnn)).isTrue();
        Method pingMethod = TwoLevelComposedClient.class.getMethod("ping");
        assertThat(ReflectUtils.isForestAnnotation(pingMethod.getAnnotation(Get.class))).isTrue();
        Method varMethod = SampleParamClient.class.getMethod("call", String.class);
        assertThat(ReflectUtils.isForestAnnotation(varMethod.getParameterAnnotations()[0][0])).isTrue();
        assertThat(ReflectUtils.isForestAnnotation((Annotation) null)).isFalse();

        // 3) ReflectUtils.copyAnnotationAttributes 支持基本类型 setter（boolean/long）与重载 setter（setBodyType）
        Method getMethod = SampleGetClient.class.getMethod("fetch");
        SampleMetaCopyAnn copyAnn = getMethod.getAnnotation(SampleMetaCopyAnn.class);
        MetaRequest metaRequest = new MetaRequest(copyAnn);
        ReflectUtils.copyAnnotationAttributes(copyAnn, metaRequest);
        assertThat(metaRequest.getUrl()).isEqualTo("/items");
        assertThat(metaRequest.isAsync()).isTrue();
        assertThat(metaRequest.getProgressStep()).isEqualTo(2048L);
        assertThat(metaRequest.getBodyType()).isEqualTo("json");
    }

    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.METHOD)
    private @interface SampleMetaCopyAnn {
        String url() default "";
        boolean async() default false;
        long progressStep() default -1L;
        String bodyType() default "";
    }

    private interface SampleParamClient {
        void call(@Var("id") String id);
    }

    private interface SampleGetClient {
        @SampleMetaCopyAnn(url = "/items", async = true, progressStep = 2048L, bodyType = "json")
        String fetch();
    }
}
