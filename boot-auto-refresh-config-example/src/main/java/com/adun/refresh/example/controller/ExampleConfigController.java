package com.adun.refresh.example.controller;

import com.adun.refresh.example.config.ExampleProperties;
import com.adun.refresh.example.service.ExampleMessageService;
import org.springframework.core.env.Environment;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 演示配置保存后 Environment、Value 注入与配置对象的实时读取结果。
 */
@RestController
@RequestMapping("/example/config")
public class ExampleConfigController {

    /** 支持重新绑定的业务配置对象。 */
    private final ExampleProperties properties;

    /** 支持重新注入 Value 的业务服务。 */
    private final ExampleMessageService messageService;

    /** 应用运行时的配置环境。 */
    private final Environment environment;

    /** 注入业务配置、业务服务与应用配置环境。 */
    public ExampleConfigController(ExampleProperties properties, ExampleMessageService messageService,
            Environment environment) {
        this.properties = properties;
        this.messageService = messageService;
        this.environment = environment;
    }

    /** 返回三种配置读取方式的当前结果，便于保存配置后直接验证。 */
    @GetMapping
    public Map<String, Object> current() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("environmentMessage", environment.getProperty("example.message", "default message"));
        result.put("valueMessage", messageService.getMessage());
        result.put("propertiesMessage", properties.getMessage());
        result.put("enabled", properties.isEnabled());
        result.put("items", properties.getItems());
        return result;
    }
}
