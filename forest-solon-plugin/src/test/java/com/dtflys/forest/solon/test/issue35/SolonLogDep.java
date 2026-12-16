package com.dtflys.forest.solon.test.issue35;

import org.noear.solon.annotation.Component;

@Component
public class SolonLogDep {
    public String marker() {
        return "solon-dep-ok";
    }
}
