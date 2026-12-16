package com.dtflys.forest.logging;

import com.dtflys.forest.config.ForestConfiguration;

/**
 * 请求日志配置信息
 *
 * @author gongjun[dt_flys@hotmail.com]
 * @since 1.5.0-BETA5
 */
public class LogConfiguration {

    /**
     * 是否允许打印请求/响应日志
     */
    private volatile boolean logEnabled;

    /**
     * 是否允许打印请求日志
     */
    private volatile boolean logRequest;

    /**
     * 是否允许打印请求头日志
     */
    private volatile boolean logRequestHeaders;

    /**
     * 是否允许打印请求体内容日志
     */
    private volatile boolean logRequestBody;

    /**
     * 是否允许打印响应状态日志
     */
    private volatile boolean logResponseStatus;

    /**
     * 是否允许打印响应头日志
     */
    private volatile boolean logResponseHeaders;

    /**
     * 是否允许打印响应内容日志
     */
    private volatile boolean logResponseContent;

    /**
     * 日志处理器
     */
    private volatile ForestLogHandler logHandler;

    /**
     * 所属全局配置（用于延迟动态解析日志处理器，不在构造期提前固化默认快照）
     */
    private volatile ForestConfiguration configuration;

    /**
     * 延迟解析的日志处理器类型（由 @LogHandler 注解写入，推迟至首次 getLogHandler 时解析）
     */
    private volatile Class<? extends ForestLogHandler> logHandlerClass;

    public LogConfiguration() {
    }

    public LogConfiguration(ForestConfiguration configuration) {
        if (configuration != null) {
            this.configuration = configuration;
            logEnabled = configuration.isLogEnabled();
            logRequest = configuration.isLogRequest();
            logRequestHeaders = configuration.isLogRequestHeaders();
            logRequestBody = configuration.isLogRequestBody();
            logResponseStatus = configuration.isLogResponseStatus();
            logResponseHeaders = configuration.isLogResponseHeaders();
            logResponseContent = configuration.isLogResponseContent();
            // 不再在构造期拷贝 configuration.getLogHandler()，统一交由 getLogHandler() 实时委派
        }
    }


    /**
     * 是否允许打印请求/响应日志
     * @return 允许为 {@code true}, 否则为 {@code false}
     */
    public boolean isLogEnabled() {
        return logEnabled;
    }

    public void setLogEnabled(boolean logEnabled) {
        this.logEnabled = logEnabled;
    }

    /**
     * 是否允许打印请求日志
     * @return 允许为 {@code true}, 否则为 {@code false}
     */
    public boolean isLogRequest() {
        return logRequest;
    }

    public void setLogRequest(boolean logRequest) {
        this.logRequest = logRequest;
    }

    /**
     * 是否允许打印请求头日志
     * @return 允许为 {@code true}, 否则为 {@code false}
     */
    public boolean isLogRequestHeaders() {
        return logRequestHeaders;
    }

    public void setLogRequestHeaders(boolean logRequestHeaders) {
        this.logRequestHeaders = logRequestHeaders;
    }

    /**
     * 是否允许打印请求体内容日志
     * @return 允许为 {@code true}, 否则为 {@code false}
     */
    public boolean isLogRequestBody() {
        return logRequestBody;
    }

    public void setLogRequestBody(boolean logRequestBody) {
        this.logRequestBody = logRequestBody;
    }

    /**
     * 是否允许打印响应日志
     *
     * @return 允许为 {@code true}, 否则为 {@code false}
     */
    public boolean isLogResponseStatus() {
        return logResponseStatus;
    }

    public void setLogResponseStatus(boolean logResponseStatus) {
        this.logResponseStatus = logResponseStatus;
    }

    /**
     * 是否允许打印响应头日志
     *
     * @return 允许为 {@code true}, 否则为 {@code false}
     */
    public boolean isLogResponseHeaders() {
        return logResponseHeaders;
    }

    public void setLogResponseHeaders(boolean logResponseHeaders) {
        this.logResponseHeaders = logResponseHeaders;
    }

    /**
     * 是否允许打印响应日志
     *
     * @return 允许为 {@code true}, 否则为 {@code false}
     */
    public boolean isLogResponseContent() {
        return logResponseContent;
    }

    public void setLogResponseContent(boolean logResponseContent) {
        this.logResponseContent = logResponseContent;
    }

    /**
     * 获取日志处理器：
     * <ol>
     *   <li>已显式设置或已完成延迟解析的 {@link #logHandler} 直接返回；</li>
     *   <li>若存在 {@link #logHandlerClass} 与 {@link #configuration}，仅在对象工厂就绪时解析并缓存；</li>
     *   <li>若仅关联了 {@link #configuration}，实时委派 {@code configuration.getLogHandler()}（不写入 {@link #logHandler} 快照）；</li>
     *   <li>纯元数据态（{@code configuration == null && logHandler == null && logHandlerClass == null}）严格返回 {@code null}，保持 v1.x 契约。</li>
     * </ol>
     *
     * @return 日志处理器接口实例
     */
    public ForestLogHandler getLogHandler() {
        if (logHandler != null) {
            return logHandler;
        }
        final ForestConfiguration cfg = this.configuration;
        final Class<? extends ForestLogHandler> handlerCls = this.logHandlerClass;
        if (handlerCls != null && cfg != null) {
            if (!cfg.getForestObjectFactory().isReady()) {
                // 容器尚未就绪时返回临时默认实例，绝不缓存污染
                return new DefaultLogHandler();
            }
            final ForestLogHandler resolved = cfg.getForestObject(handlerCls);
            if (resolved != null) {
                this.logHandler = resolved;
                return resolved;
            }
        }
        if (cfg != null) {
            final ForestLogHandler cfgHandler = cfg.getLogHandler();
            return cfgHandler != null ? cfgHandler : new DefaultLogHandler();
        }
        return null;
    }

    /**
     * 只读读取当前对象直接持有的日志处理器实例，不触发延迟解析或全局配置委派
     *
     * @return 直接持有的日志处理器实例，未设置时返回 {@code null}
     */
    public ForestLogHandler getLogHandlerDirect() {
        return logHandler;
    }

    /**
     * 设置日志处理器
     *
     * @param logHandler 日志处理器接口实例
     */
    public void setLogHandler(ForestLogHandler logHandler) {
        this.logHandler = logHandler;
    }

    public ForestConfiguration getConfiguration() {
        return configuration;
    }

    public void setConfiguration(ForestConfiguration configuration) {
        this.configuration = configuration;
    }

    public Class<? extends ForestLogHandler> getLogHandlerClass() {
        return logHandlerClass;
    }

    public void setLogHandlerClass(Class<? extends ForestLogHandler> logHandlerClass) {
        this.logHandlerClass = logHandlerClass;
    }
}
