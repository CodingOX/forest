package com.dtflys.forest.logging;

import java.util.Map;
import java.util.function.Supplier;

/**
 * SLF4J MDC 上下文透传工具类。
 * <p>由于 {@code slf4j-api} 在 {@code forest-core} 中为 {@code optional=true}，
 * 所有对 {@code org.slf4j.MDC} 的直接字节码引用均隔离在内部类 {@link Slf4jMdcBridge} 中；
 * 当类路径缺少 SLF4J 时，内部类不会被 JVM 加载或校验，自动降级为空操作而不抛出 {@link NoClassDefFoundError}。
 *
 * @since 1.9.0
 */
public final class MdcContextUtils {

    private static volatile boolean slf4jMdcAvailable = detectSlf4jMdc();

    private MdcContextUtils() {
    }

    private static boolean detectSlf4jMdc() {
        try {
            Class.forName("org.slf4j.MDC", false, MdcContextUtils.class.getClassLoader());
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 当前运行环境类路径是否包含 SLF4J MDC
     *
     * @return {@code true}: 可用，{@code false}: 不可用（自动降级）
     */
    public static boolean isAvailable() {
        return slf4jMdcAvailable;
    }

    /**
     * 在提交异步任务前捕获当前调用线程的 MDC 快照
     *
     * @return MDC 快照副本；若无上下文或类路径无 SLF4J 则返回 {@code null}
     */
    public static Map<String, String> capture() {
        if (!slf4jMdcAvailable) {
            return null;
        }
        try {
            return Slf4jMdcBridge.getCopyOfContextMap();
        } catch (LinkageError ignored) {
            // 首次触发链接/初始化异常后立即熔断降级，避免后续每次请求重复抛错
            slf4jMdcAvailable = false;
            return null;
        }
    }

    /**
     * 将捕获的调用线程 MDC 快照应用到当前执行线程，并返回执行线程原先的 MDC 快照以便 {@code finally} 恢复。
     * <p>注意：
     * <ul>
     *     <li>若调用线程无 MDC（{@code captured == null}），会清空工作线程可能残留的旧 MDC，防止串号污染；</li>
     *     <li>保存并返回 {@code previous}，确保在 {@code CallerRunsPolicy} 回退到调用线程执行时，
     *     执行结束后恢复调用线程原有上下文，不会误清调用线程 MDC。</li>
     * </ul>
     *
     * @param captured 调用线程提交前捕获的 MDC 快照
     * @return 执行线程原有的 MDC 快照（用于传给 {@link #restore(Map)}）
     */
    public static Map<String, String> apply(Map<String, String> captured) {
        if (!slf4jMdcAvailable) {
            return null;
        }
        try {
            final Map<String, String> previous = Slf4jMdcBridge.getCopyOfContextMap();
            Slf4jMdcBridge.setOrClear(captured);
            return previous;
        } catch (LinkageError ignored) {
            slf4jMdcAvailable = false;
            return null;
        }
    }

    /**
     * 在异步任务 {@code finally} 块中恢复执行线程原有 MDC 上下文
     *
     * @param previous {@link #apply(Map)} 返回的原上下文快照
     */
    public static void restore(Map<String, String> previous) {
        if (!slf4jMdcAvailable) {
            return;
        }
        try {
            Slf4jMdcBridge.setOrClear(previous);
        } catch (LinkageError ignored) {
            slf4jMdcAvailable = false;
        }
    }

    /**
     * 包装 {@link Supplier}，在提交时捕获调用线程 MDC，在执行时透传并在 {@code finally} 恢复原上下文
     *
     * @param supplier 原始任务
     * @param <R> 返回值类型
     * @return 带 MDC 透传能力的 {@link Supplier}
     */
    public static <R> Supplier<R> wrapSupplier(Supplier<R> supplier) {
        if (!slf4jMdcAvailable || supplier == null) {
            return supplier;
        }
        final Map<String, String> captured = capture();
        return () -> {
            final Map<String, String> previous = apply(captured);
            try {
                return supplier.get();
            } finally {
                restore(previous);
            }
        };
    }

    /**
     * 包装 {@link Runnable}，在提交时捕获调用线程 MDC，在执行时透传并在 {@code finally} 恢复原上下文
     *
     * @param runnable 原始任务
     * @return 带 MDC 透传能力的 {@link Runnable}
     */
    public static Runnable wrapRunnable(Runnable runnable) {
        if (!slf4jMdcAvailable || runnable == null) {
            return runnable;
        }
        final Map<String, String> captured = capture();
        return () -> {
            final Map<String, String> previous = apply(captured);
            try {
                runnable.run();
            } finally {
                restore(previous);
            }
        };
    }

    /**
     * 仅在检测到 {@code org.slf4j.MDC} 存在后才会被按需加载的桥接类
     */
    private static final class Slf4jMdcBridge {

        private static Map<String, String> getCopyOfContextMap() {
            return org.slf4j.MDC.getCopyOfContextMap();
        }

        private static void setOrClear(Map<String, String> contextMap) {
            // 兼容 SLF4J 1.7.x（部分旧适配器对 setContextMap(null) 不容忍）与 SLF4J 2.x
            if (contextMap == null || contextMap.isEmpty()) {
                org.slf4j.MDC.clear();
            } else {
                org.slf4j.MDC.setContextMap(contextMap);
            }
        }
    }
}
