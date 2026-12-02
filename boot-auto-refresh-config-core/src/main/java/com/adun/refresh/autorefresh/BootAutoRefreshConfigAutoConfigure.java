package com.adun.refresh.autorefresh;

import com.adun.refresh.autorefresh.properties.LocalConfigProperties;
import com.adun.refresh.autorefresh.localconfig.LocalConfigPropertySourceRegistry;
import com.adun.refresh.autorefresh.localconfig.LocalFileConfigWatcher;
import org.springframework.boot.autoconfigure.AutoConfigureAfter;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.cloud.autoconfigure.ConfigurationPropertiesRebinderAutoConfiguration;
import org.springframework.cloud.autoconfigure.RefreshAutoConfiguration;
import org.springframework.cloud.context.scope.refresh.RefreshScope;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 本地配置热更新的自动装配入口。
 */
@Configuration(proxyBeanMethods = false)
@AutoConfigureAfter({RefreshAutoConfiguration.class, ConfigurationPropertiesRebinderAutoConfiguration.class})
@ConditionalOnProperty(prefix = "local-config", name = "enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(LocalConfigProperties.class)
public class BootAutoRefreshConfigAutoConfigure {

    /**
     * 创建保持 Spring 配置优先级的本地属性源刷新器。
     *
     * @param context 当前应用上下文
     * @param refreshScope 业务配置刷新作用域
     * @return 本地属性源刷新器
     */
    @Bean
    @ConditionalOnMissingBean
    public LocalConfigPropertySourceRegistry localConfigPropertySourceRegistry(
            ConfigurableApplicationContext context, RefreshScope refreshScope) {
        return new LocalConfigPropertySourceRegistry(context, refreshScope);
    }

    /**
     * 创建目录事件与定时轮询共用的配置监听器。
     *
     * @param properties 监听配置参数
     * @param context 当前应用上下文
     * @param registry 本地属性源刷新器
     * @return 本地配置文件监听器
     */
    @Bean
    @ConditionalOnMissingBean
    public LocalFileConfigWatcher localFileConfigWatcher(LocalConfigProperties properties,
            ConfigurableApplicationContext context, LocalConfigPropertySourceRegistry registry) {
        return new LocalFileConfigWatcher(properties, context, registry);
    }
}
