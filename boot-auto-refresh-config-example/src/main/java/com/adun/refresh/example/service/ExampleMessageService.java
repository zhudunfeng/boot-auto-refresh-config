package com.adun.refresh.example.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.context.config.annotation.RefreshScope;
import org.springframework.stereotype.Service;

/**
 * 演示通过刷新作用域使业务服务中的 {@code @Value} 自动重新注入。
 */
@Service
@RefreshScope
public class ExampleMessageService {

    /** 业务提示语，删除配置时恢复占位符的默认值。 */
    @Value("${example.message:default message}")
    private String message;

    /** 获取当前注入的业务提示语。 */
    public String getMessage() {
        return message;
    }
}
