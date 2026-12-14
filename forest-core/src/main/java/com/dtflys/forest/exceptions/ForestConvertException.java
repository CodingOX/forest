package com.dtflys.forest.exceptions;

import com.dtflys.forest.converter.ForestConverter;

public class ForestConvertException extends ForestRuntimeException {

    private final Class<? extends ForestConverter> converterClass;

    public ForestConvertException(ForestConverter<?> converter, Throwable th) {
        super("[Forest] " + converter.getDataType().getName() +
                " converter: '" + converter.getClass().getSimpleName() +
                "' error: " + errorMessage(th), th);
        this.converterClass = converter.getClass();
    }

    private static String errorMessage(Throwable th) {
        if (th.getMessage() != null) {
            return th.getMessage();
        }
        if (th.getCause() == null || th.getClass().equals(th.getCause().getClass())) {
            return "";
        }
        return errorMessage(th.getCause());
    }

    public Class<? extends ForestConverter> getConverterClass() {
        return converterClass;
    }
}
