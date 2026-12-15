package com.dtflys.forest.proxy;

import com.dtflys.forest.annotation.BaseLifeCycle;
import com.dtflys.forest.annotation.BaseURL;
import com.dtflys.forest.annotation.MethodLifeCycle;
import com.dtflys.forest.config.ForestConfiguration;
import com.dtflys.forest.config.VariableScope;
import com.dtflys.forest.exceptions.ForestRuntimeException;
import com.dtflys.forest.http.ForestRequest;
import com.dtflys.forest.interceptor.InterceptorFactory;
import com.dtflys.forest.lifecycles.BaseAnnotationLifeCycle;
import com.dtflys.forest.logging.LogConfiguration;
import com.dtflys.forest.mapping.MappingVariable;
import com.dtflys.forest.reflection.ForestMethod;
import com.dtflys.forest.reflection.ForestVariable;
import com.dtflys.forest.reflection.MetaRequest;
import com.dtflys.forest.utils.MethodHandlesUtil;
import com.dtflys.forest.utils.ReflectUtils;

import java.lang.annotation.Annotation;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * @author gongjun[dt_flys@hotmail.com]
 * @since 2016-05-04
 */
public class InterfaceProxyHandler<T> implements InvocationHandler {

    private interface NonParamsInvocation {
        Object invoke(InterfaceProxyHandler<?> handler, Object proxy) throws Throwable;
    }

    private final static Map<String, NonParamsInvocation> NON_PARAMS_INVOCATION_MAP = new HashMap<>();

    private static void registerNonParamsInvocation(String methodName, NonParamsInvocation invocation) {
        NON_PARAMS_INVOCATION_MAP.put(methodName, invocation);
    }

    private static NonParamsInvocation getNonParamsInvocation(String methodName) {
        return NON_PARAMS_INVOCATION_MAP.get(methodName);
    }

    static {
        registerNonParamsInvocation("toString", (handler, proxy) ->
            "{Forest Proxy Object of " + handler.interfaceClass.getName() + "}"
        );
        registerNonParamsInvocation("getClass", (handler, proxy) -> proxy.getClass());
        registerNonParamsInvocation("hashCode", (handler, proxy) -> handler.hashCode());
        registerNonParamsInvocation("notify", (handler, proxy) -> {
            proxy.notify();
            return null;
        });
        registerNonParamsInvocation("notifyAll", (handler, proxy) -> {
            proxy.notifyAll();
            return null;
        });
        registerNonParamsInvocation("wait", (handler, proxy) -> {
            proxy.wait();
            return null;
        });
        registerNonParamsInvocation("getProxyHandler", (handler, proxy) -> handler);
    }

    private final ForestConfiguration configuration;

    private final ProxyFactory proxyFactory;

    private final Class<T> interfaceClass;

    private final Map<Method, ForestMethod> forestMethodMap = new HashMap<>();

    private final MetaRequest baseMetaRequest = new MetaRequest();

    private final InterceptorFactory interceptorFactory;

    private LogConfiguration baseLogConfiguration;

    private final MethodHandles.Lookup defaultMethodLookup;

    private final List<Annotation> baseAnnotations = new LinkedList<>();


    public ProxyFactory getProxyFactory() {
        return proxyFactory;
    }

    public InterfaceProxyHandler(ForestConfiguration configuration, ProxyFactory proxyFactory, Class<T> interfaceClass) {
        this.configuration = configuration;
        this.proxyFactory = proxyFactory;
        this.interfaceClass = interfaceClass;
        this.interceptorFactory = configuration.getInterceptorFactory();

        try {
            defaultMethodLookup = MethodHandlesUtil.lookup(interfaceClass);
        } catch (Throwable e) {
            throw new ForestRuntimeException(e);
        }
        prepareBaseInfo();
        initMethods();
    }

    private void prepareBaseInfo() {
        prepareBaseInfo(interfaceClass);
    }

    public Class<T> getInterfaceClass() {
        return this.interfaceClass;
    }

    public List<ForestMethod> getForestMethods() {
        return new ArrayList<>(forestMethodMap.values());
    }

    private static boolean isSystemMetaAnnotation(final Class<? extends Annotation> annType) {
        final String annName = annType.getName();
        return annName.startsWith("java.") || annName.startsWith("javax.") || annName.startsWith("kotlin.");
    }

    /**
     * 递归展开组合注解的元注解链：
     * - 采用路径级 visitingPath 防循环元注解（@A <-> @B / 自标注），同时允许兄弟组合注解复用同类元注解；
     * - 采用头插 outerChain（addFirst / removeFirst）保证传入 synthesizeOverriddenAnnotation 的外层链恒为「内 -> 外」顺序。
     */
    private void processMetaAnnotations(
            final Annotation[] annotations,
            final Set<Class<? extends Annotation>> visitingPath,
            final Deque<Annotation> outerChain) {
        for (final Annotation annotation : annotations) {
            final Class<? extends Annotation> annType = annotation.annotationType();
            if (isSystemMetaAnnotation(annType)) {
                continue;
            }
            if (!visitingPath.add(annType)) {
                continue;
            }
            try {
                final Annotation[] subAnnotations = annType.getAnnotations();
                if (subAnnotations.length > 0) {
                    outerChain.addFirst(annotation);
                    try {
                        processMetaAnnotations(subAnnotations, visitingPath, outerChain);
                    } finally {
                        outerChain.removeFirst();
                    }
                }
                applyBaseAnnotation(annotation, outerChain.isEmpty()
                        ? Collections.<Annotation>emptyList()
                        : new ArrayList<>(outerChain));
            } finally {
                visitingPath.remove(annType);
            }
        }
    }

    @SuppressWarnings({"deprecation", "unchecked"})
    private void applyBaseAnnotation(final Annotation annotation, final List<Annotation> outerAnnotations) {
        final Annotation effectiveAnnotation = ReflectUtils.synthesizeOverriddenAnnotation(annotation, outerAnnotations);
        if (effectiveAnnotation instanceof BaseURL) {
            final BaseURL baseURLAnn = (BaseURL) effectiveAnnotation;
            final String value = baseURLAnn.value();
            if (value == null || value.trim().length() == 0) {
                return;
            }
            baseMetaRequest.setUrl(value.trim());
        } else {
            final Class<? extends Annotation> annType = effectiveAnnotation.annotationType();
            final BaseLifeCycle baseLifeCycle = annType.getAnnotation(BaseLifeCycle.class);
            final MethodLifeCycle methodLifeCycle = annType.getAnnotation(MethodLifeCycle.class);
            if (baseLifeCycle != null || methodLifeCycle != null) {
                if (baseLifeCycle != null) {
                    final Class<? extends BaseAnnotationLifeCycle> interceptorClass = baseLifeCycle.value();
                    if (interceptorClass != null) {
                        final BaseAnnotationLifeCycle baseInterceptor = interceptorFactory.getInterceptor(interceptorClass);
                        baseInterceptor.onProxyHandlerInitialized(this, effectiveAnnotation);
                    }
                }
                baseAnnotations.add(effectiveAnnotation);
            }
        }
    }

    private void prepareBaseInfo(Class<?> clazz) {
        Class<?>[] superClasses = clazz.getInterfaces();
        for (Class<?> superClass : superClasses) {
            prepareBaseInfo(superClass);
        }
        final Annotation[] annotations = clazz.getAnnotations();
        // 同接口严格遵循「父接口 -> 当前接口组合元注解 -> 当前接口直接注解」优先级，防止直接 @BaseRequest 被后方组合注解覆盖
        for (final Annotation annotation : annotations) {
            final Class<? extends Annotation> annType = annotation.annotationType();
            if (isSystemMetaAnnotation(annType)) {
                continue;
            }
            final Annotation[] subAnnotations = annType.getAnnotations();
            if (subAnnotations.length > 0) {
                final Set<Class<? extends Annotation>> visitingPath = new HashSet<>();
                visitingPath.add(annType);
                final Deque<Annotation> outerChain = new ArrayDeque<>();
                outerChain.addFirst(annotation);
                processMetaAnnotations(subAnnotations, visitingPath, outerChain);
            }
        }
        for (final Annotation annotation : annotations) {
            final Class<? extends Annotation> annType = annotation.annotationType();
            if (isSystemMetaAnnotation(annType)) {
                continue;
            }
            applyBaseAnnotation(annotation, Collections.<Annotation>emptyList());
        }
    }


    private void initMethods() {
        initMethods(interfaceClass);
    }

    private void initMethods(Class<?> clazz) {
        Class<?>[] superClasses = clazz.getInterfaces();
        for (Class<?> superClass : superClasses) {
            initMethods(superClass);
        }

        Method[] methods = clazz.getDeclaredMethods();
        for (int i = 0; i < methods.length; i++) {
            Method method = methods[i];
            if (method.isDefault()) {
                continue;
            }
            ForestMethod forestMethod = new ForestMethod(this, configuration, method);
            forestMethodMap.put(method, forestMethod);
        }
    }


    /**
     * 调用 Forest 动态代理接口对象的方法
     *
     * @param proxy 动态代理对象
     * @param method 所要调用的方法 {@link Method}对象
     * @param args 所要调用方法的入参数组
     * @return 方法调用返回结果
     * @throws Throwable 方法调用过程中可能抛出的异常
     */
    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        String methodName = method.getName();
        if (method.isDefault()) {
          return invokeDefaultMethod(proxy, method, args);
        }
        ForestMethod forestMethod = forestMethodMap.get(method);
        if (forestMethod == null) {
            if (args == null || args.length == 0) {
                NonParamsInvocation invocation = getNonParamsInvocation(methodName);
                if (invocation != null) {
                    return invocation.invoke(this, proxy);
                }
            }
            if (args != null && args.length == 1) {
                if ("equals".equals(methodName)) {
                    Object obj = args[0];
                    if (Proxy.isProxyClass(obj.getClass())) {
                        InvocationHandler h1 = Proxy.getInvocationHandler(proxy);
                        InvocationHandler h2 = Proxy.getInvocationHandler(obj);
                        return h1.equals(h2);
                    }
                    return false;
                }
                if ("wait".equals(methodName) && args[0] instanceof Long) {
                    proxy.wait((Long) args[0]);
                }
            }
            if (args != null && args.length == 2 &&
                    args[0] instanceof Long &&
                    args[1] instanceof Integer) {
                if ("wait".equals(methodName)) {
                    proxy.wait((Long) args[0], (Integer) args[1]);
                }
            }
            throw new NoSuchMethodError(method.getName());
        }
        return forestMethod.invoke(args);
    }

  private Object invokeDefaultMethod(Object proxy, Method method, Object[] args)
          throws Throwable {
    return defaultMethodLookup.findSpecial(interfaceClass, method.getName(), MethodType.methodType(method.getReturnType(),
                    method.getParameterTypes()), interfaceClass)
            .bindTo(proxy).invokeWithArguments(args);
  }

    public MetaRequest getBaseMetaRequest() {
        return baseMetaRequest;
    }

/*
    @Override
    public boolean isVariableDefined(String name) {
        return configuration.isVariableDefined(name);
    }
*/

/*
    @Override
    public Object getVariableValue(String name) {
        return configuration.getVariableValue(name);
    }
*/

/*
    @Override
    public <R> R getVariableValue(String name, Class<R> clazz) {
        return configuration.getVariableValue(name, clazz);
    }
*/

/*
    @Override
    public Object getVariableValue(String name, ForestRequest request) {
        return configuration.getVariableValue(name, request);
    }
*/

/*
    @Override
    public <R> R getVariableValue(String name, ForestRequest request, Class<R> clazz) {
        return configuration.getVariableValue(name, clazz);
    }
*/


//    @Override
//    public ForestVariable getVariable(String name) {
//        return configuration.getVariable(name);
//    }

    public ForestConfiguration getConfiguration() {
        return configuration;
    }

    public LogConfiguration getBaseLogConfiguration() {
        return baseLogConfiguration;
    }

    public void setBaseLogConfiguration(LogConfiguration baseLogConfiguration) {
        this.baseLogConfiguration = baseLogConfiguration;
    }
}
