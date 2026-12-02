package com.adun.refresh.autorefresh.domain.exceptions;

import com.adun.refresh.autorefresh.domain.enums.LocalConfigErrorCode;
import lombok.Getter;

/**
 * 携带独立错误码的配置热更新异常。
 */
@Getter
public class LocalConfigException extends RuntimeException {

    /** 序列化版本。 */
    private static final long serialVersionUID = 1L;

    /** 异常对应的独立错误码。 */
    private final LocalConfigErrorCode errorCode;

    /**
     * 创建不包含配置明文的业务异常。
     *
     * @param errorCode 独立错误码
     * @param cause 原始异常
     */
    public LocalConfigException(LocalConfigErrorCode errorCode, Throwable cause) {
        super(errorCode.getCode() + ": " + errorCode.getDescription(), cause);
        this.errorCode = errorCode;
    }
}
