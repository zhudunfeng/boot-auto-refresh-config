package com.adun.refresh.example.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.cloud.context.config.annotation.RefreshScope;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 演示支持热更新的业务配置，刷新作用域使删除的配置也能恢复字段默认值。
 */
@Component
@RefreshScope
@ConfigurationProperties(prefix = "example")
public class ExampleProperties {

    /** 业务提示语，未配置时使用默认内容。 */
    private String message = "default message";

    /** 业务功能开关，未配置时关闭。 */
    private boolean enabled;

    /** 业务项目列表，未配置时为空。 */
    private List<String> items = new ArrayList<>();

    /** 获取当前业务提示语。 */
    public String getMessage() {
        return message;
    }

    /** 设置绑定后的业务提示语。 */
    public void setMessage(String message) {
        this.message = message;
    }

    /** 获取当前业务功能开关。 */
    public boolean isEnabled() {
        return enabled;
    }

    /** 设置绑定后的业务功能开关。 */
    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    /** 获取当前业务项目列表。 */
    public List<String> getItems() {
        return items;
    }

    /** 设置绑定后的业务项目列表。 */
    public void setItems(List<String> items) {
        this.items = items;
    }
}
