package com.dtflys.forest.lifecycles.logging;

import com.dtflys.forest.annotation.LogEnabled;
import com.dtflys.forest.config.ForestConfiguration;
import com.dtflys.forest.lifecycles.BaseAnnotationLifeCycle;
import com.dtflys.forest.lifecycles.MethodAnnotationLifeCycle;
import com.dtflys.forest.logging.LogConfiguration;
import com.dtflys.forest.proxy.InterfaceProxyHandler;
import com.dtflys.forest.reflection.ForestMethod;
import com.dtflys.forest.reflection.MetaRequest;

import java.util.Optional;

public class BaseLogEnabledLifeCycle implements BaseAnnotationLifeCycle<LogEnabled> {

    @Override
    public void onProxyHandlerInitialized(InterfaceProxyHandler interfaceProxyHandler, LogEnabled annotation) {
        final LogConfiguration logConfiguration = Optional.ofNullable(interfaceProxyHandler.getBaseLogConfiguration())
                .orElseGet(() -> {
                    final LogConfiguration conf = new LogConfiguration();
                    interfaceProxyHandler.setBaseLogConfiguration(conf);
                    return conf;
                });
        final boolean logEnabled = annotation.value();
        final boolean logRequest = annotation.logRequest();
        final boolean logRequestHeaders = annotation.logRequestHeaders();
        final boolean logRequestBody = annotation.logRequestBody();
        final boolean logResponseStatus = annotation.logResponseStatus();
        final boolean logResponseHeaders = annotation.logResponseHeaders();
        final boolean logResponseContent = annotation.logResponseContent();
        logConfiguration.setLogEnabled(logEnabled);
        logConfiguration.setLogRequest(logRequest);
        logConfiguration.setLogRequestHeaders(logRequestHeaders);
        logConfiguration.setLogRequestBody(logRequestBody);
        logConfiguration.setLogResponseStatus(logResponseStatus);
        logConfiguration.setLogResponseHeaders(logResponseHeaders);
        logConfiguration.setLogResponseContent(logResponseContent);
    }

}
