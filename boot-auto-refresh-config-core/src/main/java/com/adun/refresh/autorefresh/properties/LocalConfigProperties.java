package com.adun.refresh.autorefresh.properties;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 本地配置热更新参数，监听行为在启动时确定，修改这些参数需要重启。
 */
@Data
@ConfigurationProperties(prefix = "local-config")
public class LocalConfigProperties {

    /** 是否启用本地配置热更新，默认启用。 */
    private boolean enabled = true;

    /** 内容轮询间隔，单位毫秒；默认 1000，设置为 0 时只使用文件系统事件。 */
    private long pollInterval = 1000L;

    /** 是否启用目录文件事件监听；网络盘等事件不可靠的环境可关闭并保留轮询。 */
    private boolean watchEnabled = true;

    /** 连续文件事件的防抖等待时间，单位毫秒，默认 200；用于合并重复保存和原子替换。 */
    private long watchDelay = 200L;
}
