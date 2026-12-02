package com.adun.refresh.autorefresh.localconfig;

import com.adun.refresh.autorefresh.domain.enums.LocalConfigErrorCode;
import com.adun.refresh.autorefresh.domain.exceptions.LocalConfigException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.config.ConfigDataEnvironmentPostProcessor;
import org.springframework.boot.context.config.ConfigDataEnvironmentUpdateListener;
import org.springframework.boot.context.config.ConfigDataLocation;
import org.springframework.boot.context.config.ConfigDataResource;
import org.springframework.boot.context.config.StandardConfigDataResource;
import org.springframework.cloud.context.environment.EnvironmentChangeEvent;
import org.springframework.cloud.context.properties.ConfigurationPropertiesRebinder;
import org.springframework.cloud.context.scope.refresh.RefreshScope;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.CompositePropertySource;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.StandardEnvironment;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 在隔离环境中按 Spring Boot 原生规则重新加载配置，再整体替换原位置的配置属性源。
 */
@Slf4j
public class LocalConfigPropertySourceRegistry {

    /** 本地配置组属性源名称，插入位置沿用启动时配置文件所在位置。 */
    public static final String SOURCE_NAME = "localConfigFileProperties";

    /** 临时冻结启动环境的属性源名称，不会提交到业务环境。 */
    private static final String FROZEN_PROFILES_SOURCE = "localConfigFrozenProfiles";

    /** Spring Boot 配置文件属性源的稳定名称前缀。 */
    private static final String CONFIG_SOURCE_PREFIX = "Config resource '";

    /** 应用上下文及事件发布入口。 */
    private final ConfigurableApplicationContext context;

    /** 业务使用的实际配置环境。 */
    private final ConfigurableEnvironment environment;

    /** 负责使刷新作用域中的业务 Bean 在下次访问时重新创建。 */
    private final RefreshScope refreshScope;

    /** 记录物理配置路径并映射开发资源的加载器。 */
    private final LocalConfigResourceLoader resourceLoader;

    /** 启动时的激活环境，不允许保存配置时切换运行环境。 */
    private final String[] activeProfiles;

    /** 启动时的默认环境。 */
    private final String[] defaultProfiles;

    /**
     * 创建本地属性源刷新器。
     *
     * @param context 应用上下文
     * @param refreshScope 刷新作用域
     */
    public LocalConfigPropertySourceRegistry(ConfigurableApplicationContext context, RefreshScope refreshScope) {
        this.context = context;
        this.environment = context.getEnvironment();
        this.refreshScope = refreshScope;
        this.resourceLoader = new LocalConfigResourceLoader(context);
        this.activeProfiles = environment.getActiveProfiles().clone();
        this.defaultProfiles = environment.getDefaultProfiles().clone();
    }

    /**
     * 解析配置以发现文件和目录，不修改业务环境。
     */
    public synchronized void discover() {
        loadConfiguration();
    }

    /**
     * 返回 Spring 已访问的本地配置路径，包括尚不存在的可选配置。
     *
     * @return 配置文件及目录的路径快照
     */
    public Set<Path> getWatchedPaths() {
        return resourceLoader.getWatchedPaths();
    }

    /**
     * 重新加载本地文件，保持配置优先级并同步刷新业务 Bean。
     *
     * @return 实际生效值发生变化的配置键
     */
    public synchronized Set<String> refresh() {
        StandardEnvironment candidate = loadConfiguration();
        List<PropertySource<?>> previous = currentConfigurationSources();
        List<PropertySource<?>> replacement = configurationSources(candidate);
        Set<String> keys = new LinkedHashSet<>();
        collectKeys(previous, keys);
        collectKeys(replacement, keys);
        Set<String> changedKeys = new LinkedHashSet<>();
        for (String key : keys) {
            if (!Objects.equals(environment.getProperty(key), candidate.getProperty(key))) {
                changedKeys.add(key);
            }
        }
        // 配置组采用一次替换，旧文件或旧文档被删除后不会遗留启动时的属性源。
        install(replacement);
        if (changedKeys.isEmpty()) {
            return Collections.emptySet();
        }
        try {
            notifyBeans(changedKeys);
        } catch (Exception exception) {
            install(previous);
            try {
                notifyBeans(changedKeys);
            } catch (Exception rollbackException) {
                log.error("[{}] {}，异常类型={}", LocalConfigErrorCode.ROLLBACK_FAILED.getCode(),
                        LocalConfigErrorCode.ROLLBACK_FAILED.getDescription(),
                        rollbackException.getClass().getSimpleName());
            }
            throw new LocalConfigException(LocalConfigErrorCode.REFRESH_FAILED, exception);
        }
        log.info("[local-config] 本地配置刷新完成，变更配置键={}，数量={}", changedKeys, changedKeys.size());
        return Collections.unmodifiableSet(changedKeys);
    }

    /**
     * 在不含旧配置文件的隔离环境中执行 Spring Boot 原生配置加载。
     *
     * @return 完整解析后的候选环境
     */
    private StandardEnvironment loadConfiguration() {
        StandardEnvironment candidate = new StandardEnvironment();
        MutablePropertySources sources = candidate.getPropertySources();
        for (PropertySource<?> source : new ArrayList<>(configurationList(sources))) {
            sources.remove(source.getName());
        }
        for (PropertySource<?> source : environment.getPropertySources()) {
            if (!isConfigurationSource(source) && !"configurationProperties".equals(source.getName())) {
                sources.addLast(source);
            }
        }
        Map<String, Object> profiles = new LinkedHashMap<>();
        profiles.put("spring.profiles.active", String.join(",", activeProfiles));
        profiles.put("spring.profiles.default", String.join(",", defaultProfiles));
        sources.addFirst(new MapPropertySource(FROZEN_PROFILES_SOURCE, profiles));
        candidate.setActiveProfiles(activeProfiles);
        candidate.setDefaultProfiles(defaultProfiles);
        try {
            // 交给 ConfigData 处理三种文件格式、多文档、环境激活和配置导入，避免自行复制优先级规则。
            ConfigDataEnvironmentPostProcessor.applyTo(candidate, resourceLoader, null,
                    Arrays.asList(activeProfiles), new ConfigDataEnvironmentUpdateListener() {
                        /** 将通配目录和导入配置最终解析出的实际本地文件纳入监听。 */
                        @Override
                        public void onPropertySourceAdded(PropertySource<?> propertySource,
                                ConfigDataLocation location, ConfigDataResource resource) {
                            if (resource instanceof StandardConfigDataResource) {
                                resourceLoader.track(((StandardConfigDataResource) resource).getResource());
                            }
                        }
                    });
        } catch (Exception exception) {
            throw new LocalConfigException(LocalConfigErrorCode.LOAD_FAILED, exception);
        }
        // include 和 group 仍可能派生新环境，必须阻止配置文件重载偷偷切换运行环境。
        if (!sameProfiles(activeProfiles, candidate.getActiveProfiles())
                || !sameProfiles(defaultProfiles, candidate.getDefaultProfiles())) {
            throw new LocalConfigException(LocalConfigErrorCode.PROFILE_CHANGE_REQUIRES_RESTART, null);
        }
        sources.remove(FROZEN_PROFILES_SOURCE);
        return candidate;
    }

    /**
     * 比较启动时与候选环境的环境集合，忽略无意义的重复项和排序差异。
     *
     * @param expected 启动时固定的环境
     * @param actual 重新加载后得到的环境
     * @return 是否仍属于同一组运行环境
     */
    private boolean sameProfiles(String[] expected, String[] actual) {
        return new LinkedHashSet<>(Arrays.asList(expected)).equals(new LinkedHashSet<>(Arrays.asList(actual)));
    }

    /**
     * 获取业务环境中上一轮有效的配置文件属性源。
     *
     * @return 由高到低排列的配置文件属性源
     */
    private List<PropertySource<?>> currentConfigurationSources() {
        PropertySource<?> group = environment.getPropertySources().get(SOURCE_NAME);
        if (group instanceof CompositePropertySource) {
            return new ArrayList<>(((CompositePropertySource) group).getPropertySources());
        }
        return configurationSources(environment);
    }

    /**
     * 提取环境中的配置文件属性源，保留 Spring 给出的顺序。
     *
     * @param sourceEnvironment 待检查环境
     * @return 配置文件属性源
     */
    private List<PropertySource<?>> configurationSources(ConfigurableEnvironment sourceEnvironment) {
        List<PropertySource<?>> result = new ArrayList<>();
        for (PropertySource<?> source : sourceEnvironment.getPropertySources()) {
            if (isConfigurationSource(source)) {
                result.add(source);
            }
        }
        return result;
    }

    /**
     * 判断属性源是否属于当前组件管理的配置组。
     *
     * @param source 属性源
     * @return 是否为配置文件属性源
     */
    private boolean isConfigurationSource(PropertySource<?> source) {
        return SOURCE_NAME.equals(source.getName()) || source.getName().startsWith(CONFIG_SOURCE_PREFIX);
    }

    /**
     * 在启动配置所在位置安装可原子替换的配置组。
     *
     * @param replacements 新配置文件属性源
     */
    private void install(List<PropertySource<?>> replacements) {
        CompositePropertySource group = new CompositePropertySource(SOURCE_NAME);
        for (PropertySource<?> source : replacements) {
            group.addPropertySource(source);
        }
        MutablePropertySources sources = environment.getPropertySources();
        if (sources.contains(SOURCE_NAME)) {
            sources.replace(SOURCE_NAME, group);
            return;
        }
        List<PropertySource<?>> original = configurationSources(environment);
        if (!original.isEmpty()) {
            sources.replace(original.get(0).getName(), group);
            for (int index = 1; index < original.size(); index++) {
                sources.remove(original.get(index).getName());
            }
        } else if (sources.contains("defaultProperties")) {
            sources.addBefore("defaultProperties", group);
        } else {
            sources.addLast(group);
        }
    }

    /**
     * 收集需要比较生效值的配置键。
     *
     * @param sources 新旧配置文件属性源
     * @param keys 配置键集合
     */
    private void collectKeys(List<PropertySource<?>> sources, Set<String> keys) {
        for (PropertySource<?> source : sources) {
            if (source instanceof EnumerablePropertySource) {
                keys.addAll(Arrays.asList(((EnumerablePropertySource<?>) source).getPropertyNames()));
            }
        }
    }

    /**
     * 通知普通配置 Bean 重绑定并清空刷新作用域中的旧业务实例。
     *
     * @param changedKeys 实际发生变化的配置键
     */
    private void notifyBeans(Set<String> changedKeys) {
        context.publishEvent(new EnvironmentChangeEvent(context, changedKeys));
        ConfigurationPropertiesRebinder rebinder = context.getBeanProvider(ConfigurationPropertiesRebinder.class)
                .getIfAvailable();
        if (rebinder != null && !rebinder.getErrors().isEmpty()) {
            throw new LocalConfigException(LocalConfigErrorCode.REFRESH_FAILED,
                    rebinder.getErrors().values().iterator().next());
        }
        refreshScope.refreshAll();
    }

    /**
     * 将可迭代属性源转换成可安全删除的列表快照。
     *
     * @param sources 属性源集合
     * @return 属性源列表
     */
    private List<PropertySource<?>> configurationList(MutablePropertySources sources) {
        List<PropertySource<?>> result = new ArrayList<>();
        sources.forEach(result::add);
        return result;
    }
}
