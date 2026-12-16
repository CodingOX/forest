package com.dtflys.forest.solon.test.issue35;

import com.dtflys.forest.logging.DefaultLogHandler;
import com.dtflys.forest.logging.RequestLogMessage;
import org.noear.solon.annotation.Component;
import org.noear.solon.annotation.Inject;

import java.util.concurrent.atomic.AtomicInteger;

@Component
public class SolonDiLogHandler extends DefaultLogHandler {

    @Inject("${demo.solon.prefix}")
    private String prefix;

    @Inject
    private SolonLogDep logDep;

    private final AtomicInteger calls = new AtomicInteger(0);

    @Override
    public void logRequest(RequestLogMessage requestLogMessage) {
        calls.incrementAndGet();
        super.logRequest(requestLogMessage);
    }

    public String getPrefix() {
        return prefix;
    }

    public SolonLogDep getLogDep() {
        return logDep;
    }

    public int getCalls() {
        return calls.get();
    }
}
