package com.adun.refresh.autorefresh.localconfig;

import com.adun.refresh.autorefresh.domain.enums.LocalConfigErrorCode;
import com.adun.refresh.autorefresh.domain.exceptions.LocalConfigException;
import com.adun.refresh.autorefresh.properties.LocalConfigProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.event.EventListener;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.ClosedWatchServiceException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardWatchEventKinds;
import java.nio.file.WatchKey;
import java.nio.file.WatchService;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * 目录事件加速、内容轮询兜底的本地配置监听器。
 */
@Slf4j
public class LocalFileConfigWatcher implements DisposableBean {

    /** 所属应用上下文，用于过滤父子容器的重复就绪事件。 */
    private final ConfigurableApplicationContext context;

    /** 负责候选配置解析与生效的注册器。 */
    private final LocalConfigPropertySourceRegistry registry;

    /** 启动时冻结的监听总开关。 */
    private final boolean enabled;

    /** 启动时冻结的内容轮询间隔，单位毫秒。 */
    private final long pollInterval;

    /** 启动时冻结的目录事件开关。 */
    private final boolean watchEnabled;

    /** 启动时冻结的目录事件防抖间隔，单位毫秒。 */
    private final long watchDelay;

    /** 保证只建立一组监听线程的运行标记。 */
    private final AtomicBoolean running = new AtomicBoolean(false);

    /** 已成功应用的文件内容快照，失败时不会更新。 */
    private Map<Path, String> acceptedSnapshot = Collections.emptyMap();

    /** 已注册目录及监听键，用于处理目录删除后重新创建。 */
    private final Map<Path, WatchKey> registeredDirectories = new LinkedHashMap<>();

    /** 串行执行轮询与防抖刷新的守护线程。 */
    private ScheduledExecutorService scheduler;

    /** 阻塞接收文件系统事件的守护线程。 */
    private ExecutorService watchExecutor;

    /** 本地文件系统目录事件服务。 */
    private WatchService watchService;

    /** 尚未执行的文件事件防抖任务。 */
    private ScheduledFuture<?> pendingCheck;

    /**
     * 读取并冻结本轮启动的监听参数。
     *
     * @param properties 监听配置参数
     * @param context 当前应用上下文
     * @param registry 配置属性源刷新器
     */
    public LocalFileConfigWatcher(LocalConfigProperties properties, ConfigurableApplicationContext context,
                                  LocalConfigPropertySourceRegistry registry) {
        this.context = context;
        this.registry = registry;
        this.enabled = properties.isEnabled();
        this.pollInterval = properties.getPollInterval();
        this.watchEnabled = properties.isWatchEnabled();
        this.watchDelay = properties.getWatchDelay();
        if (pollInterval < 0 || watchDelay < 0 || (enabled && pollInterval == 0 && !watchEnabled)) {
            throw new LocalConfigException(LocalConfigErrorCode.INVALID_SETTINGS, null);
        }
    }

    /**
     * 在当前容器完全就绪后启动，避免在业务 Bean 创建过程中刷新。
     *
     * @param event 应用就绪事件
     */
    @EventListener(ApplicationReadyEvent.class)
    public void onApplicationReady(ApplicationReadyEvent event) {
        if (event.getApplicationContext() == context) {
            start();
        }
    }

    /**
     * 建立文件基线并启动串行刷新与目录监听。
     */
    public synchronized void start() {
        if (!enabled || !running.compareAndSet(false, true)) {
            return;
        }
        scheduler = Executors.newSingleThreadScheduledExecutor(daemonFactory("local-config-refresher"));
        try {
            // 启动时也加载一次源码资源，避免 IDE 尚未复制的修改被错误地作为已生效基线。
            registry.discover();
            Map<Path, String> before = snapshot();
            registry.refresh();
            Map<Path, String> after = snapshot();
            // 建立基线期间又有保存时不能确认新指纹，否则这次保存可能永远不会生效。
            if (before.equals(after)) {
                acceptedSnapshot = after;
            }
        } catch (LocalConfigException exception) {
            logFailure(exception);
        }
        if (watchEnabled) {
            try {
                watchService = java.nio.file.FileSystems.getDefault().newWatchService();
                registerDirectories();
                watchExecutor = Executors.newSingleThreadExecutor(daemonFactory("local-config-watcher"));
                watchExecutor.execute(this::watchLoop);
            } catch (IOException exception) {
                logFailure(new LocalConfigException(LocalConfigErrorCode.WATCH_SERVICE_FAILED, exception));
                if (pollInterval == 0) {
                    destroy();
                    throw new LocalConfigException(LocalConfigErrorCode.WATCH_SERVICE_FAILED, exception);
                }
            }
        }
        if (pollInterval > 0) {
            scheduler.scheduleWithFixedDelay(this::checkNow, pollInterval, pollInterval, TimeUnit.MILLISECONDS);
        }
        // 监听注册后再补查一次，覆盖建立基线与注册目录之间发生保存的短暂窗口。
        requestCheck();
        log.info("[local-config] 本地配置监听已启动，监听路径={}，轮询间隔={}毫秒，目录事件={}，防抖={}毫秒",
                registry.getWatchedPaths(), pollInterval, watchEnabled, watchDelay);
    }

    /**
     * 检查内容变化并串行刷新；失败后保留成功快照，下一轮继续重试。
     */
    public synchronized void checkNow() {
        if (!running.get()) {
            return;
        }
        try {
            Map<Path, String> before = snapshot();
            if (!before.equals(acceptedSnapshot)) {
                registry.refresh();
                Map<Path, String> after = snapshot();
                // 保存过程中内容再次改变时不提前提交指纹，确保后续仍能检测到这次写入。
                if (before.equals(after)) {
                    acceptedSnapshot = after;
                }
            }
            registerDirectories();
        } catch (LocalConfigException exception) {
            logFailure(exception);
        } catch (Exception exception) {
            logFailure(new LocalConfigException(LocalConfigErrorCode.REFRESH_FAILED, exception));
        }
    }

    /**
     * 判断监听器是否处于运行状态。
     *
     * @return 是否正在运行
     */
    public boolean isRunning() {
        return running.get();
    }

    /**
     * 计算已发现路径的内容指纹，目录同时检查子目录以捕获新增的外置配置。
     *
     * @return 文件与目录内容指纹
     */
    private Map<Path, String> snapshot() {
        Map<Path, String> result = new LinkedHashMap<>();
        try {
            for (Path path : registry.getWatchedPaths()) {
                if (Files.isRegularFile(path)) {
                    result.put(path, fingerprint(Files.readAllBytes(path)));
                } else if (Files.isDirectory(path)) {
                    try (Stream<Path> paths = Files.walk(path, 2)) {
                        List<String> entries = paths.filter(candidate -> !candidate.equals(path))
                                .filter(candidate -> Files.isDirectory(candidate) || isConfigFile(candidate))
                                .map(candidate -> path.relativize(candidate).toString())
                                .sorted().collect(Collectors.toList());
                        result.put(path, fingerprint(String.join("\n", entries).getBytes(StandardCharsets.UTF_8)));
                    }
                } else {
                    result.put(path, "不存在");
                }
            }
        } catch (IOException exception) {
            throw new LocalConfigException(LocalConfigErrorCode.SNAPSHOT_FAILED, exception);
        }
        return result;
    }

    /**
     * 判断目录中新出现的文件是否为支持的配置格式。
     *
     * @param path 文件路径
     * @return 是否为 properties、yml 或 yaml 文件
     */
    private boolean isConfigFile(Path path) {
        String name = path.getFileName().toString();
        return name.endsWith(".properties") || name.endsWith(".yml") || name.endsWith(".yaml");
    }

    /**
     * 生成内容指纹，避免修改时间未变化或同长度覆盖导致漏报。
     *
     * @param content 文件或目录内容
     * @return 内容指纹
     */
    private String fingerprint(byte[] content) {
        try {
            return Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException exception) {
            throw new LocalConfigException(LocalConfigErrorCode.SNAPSHOT_FAILED, exception);
        }
    }

    /**
     * 为配置路径注册目录监听，路径不存在时先监听最近的现有父目录。
     */
    private void registerDirectories() {
        if (watchService == null) {
            return;
        }
        Set<Path> directories = new LinkedHashSet<>();
        for (Path path : registry.getWatchedPaths()) {
            Path directory = Files.isDirectory(path) ? path : path.getParent();
            while (directory != null && !Files.isDirectory(directory)) {
                directory = directory.getParent();
            }
            if (directory != null) {
                directories.add(directory);
            }
        }
        registeredDirectories.entrySet().removeIf(entry -> !entry.getValue().isValid());
        for (Path directory : directories) {
            if (!registeredDirectories.containsKey(directory)) {
                try {
                    WatchKey key = directory.register(watchService, StandardWatchEventKinds.ENTRY_CREATE,
                            StandardWatchEventKinds.ENTRY_MODIFY, StandardWatchEventKinds.ENTRY_DELETE);
                    registeredDirectories.put(directory, key);
                } catch (IOException exception) {
                    log.warn("[{}] {}，目录={}", LocalConfigErrorCode.WATCH_REGISTRATION_FAILED.getCode(),
                            LocalConfigErrorCode.WATCH_REGISTRATION_FAILED.getDescription(), directory);
                }
            }
        }
    }

    /**
     * 接收目录事件，仅触发内容检查，编辑器原子替换不会使监听永久失效。
     */
    private void watchLoop() {
        while (running.get()) {
            try {
                WatchKey key = watchService.take();
                if (!key.pollEvents().isEmpty()) {
                    requestCheck();
                }
                key.reset();
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                return;
            } catch (ClosedWatchServiceException exception) {
                return;
            } catch (Exception exception) {
                logFailure(new LocalConfigException(LocalConfigErrorCode.WATCH_SERVICE_FAILED, exception));
                return;
            }
        }
    }

    /**
     * 合并短时间内的重复文件事件，将检查投递到同一个串行执行器。
     */
    private synchronized void requestCheck() {
        if (!running.get() || scheduler == null || scheduler.isShutdown()) {
            return;
        }
        if (pendingCheck != null) {
            pendingCheck.cancel(false);
        }
        pendingCheck = scheduler.schedule(this::checkNow, watchDelay, TimeUnit.MILLISECONDS);
    }

    /**
     * 创建随应用退出的守护线程。
     *
     * @param name 线程名称
     * @return 守护线程工厂
     */
    private ThreadFactory daemonFactory(String name) {
        return runnable -> {
            Thread thread = new Thread(runnable, name);
            thread.setDaemon(true);
            return thread;
        };
    }

    /**
     * 输出稳定错误码和中文说明，避免解析异常把敏感配置明文写入日志。
     *
     * @param exception 本地配置热更新异常
     */
    private void logFailure(LocalConfigException exception) {
        Throwable cause = exception.getCause();
        log.error("[{}] {}，异常类型={}", exception.getErrorCode().getCode(),
                exception.getErrorCode().getDescription(), cause == null ? "无" : cause.getClass().getSimpleName());
    }

    /**
     * 应用关闭时释放监听服务、排队任务与后台线程。
     */
    @Override
    public synchronized void destroy() {
        if (!running.getAndSet(false)) {
            return;
        }
        if (pendingCheck != null) {
            pendingCheck.cancel(false);
        }
        if (watchService != null) {
            try {
                watchService.close();
            } catch (IOException exception) {
                logFailure(new LocalConfigException(LocalConfigErrorCode.WATCH_SERVICE_FAILED, exception));
            }
        }
        if (watchExecutor != null) {
            watchExecutor.shutdownNow();
        }
        if (scheduler != null) {
            scheduler.shutdownNow();
        }
        registeredDirectories.clear();
        log.info("[local-config] 本地配置监听已关闭，后台线程已释放");
    }
}
