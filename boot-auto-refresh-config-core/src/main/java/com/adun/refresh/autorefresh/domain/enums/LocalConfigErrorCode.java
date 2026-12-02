package com.adun.refresh.autorefresh.domain.enums;

import lombok.Getter;

/**
 * 本地配置热更新错误码，每种错误原因使用独立且稳定的编号。
 */
@Getter
public enum LocalConfigErrorCode {

    /** 监听参数非法。 */
    INVALID_SETTINGS("LC001", "本地配置监听参数非法"),
    /** 开发资源目录发现失败。 */
    RESOURCE_DISCOVERY_FAILED("LC002", "本地配置资源发现失败"),
    /** 文件内容快照读取失败。 */
    SNAPSHOT_FAILED("LC003", "本地配置文件快照读取失败"),
    /** Spring 配置解析失败。 */
    LOAD_FAILED("LC004", "本地配置解析失败，保留上一次有效配置"),
    /** 业务配置绑定或刷新失败。 */
    REFRESH_FAILED("LC005", "业务配置刷新失败，恢复上一次有效配置"),
    /** 文件系统监听服务不可用。 */
    WATCH_SERVICE_FAILED("LC006", "本地目录事件监听不可用"),
    /** 目录监听注册失败。 */
    WATCH_REGISTRATION_FAILED("LC007", "本地配置目录监听注册失败"),
    /** 刷新失败后恢复业务绑定失败。 */
    ROLLBACK_FAILED("LC008", "恢复业务配置绑定失败"),
    /** 配置修改派生了新的运行环境，必须重启后才能生效。 */
    PROFILE_CHANGE_REQUIRES_RESTART("LC009", "配置变更引入新的运行环境，请重启应用后生效");

    /** 对外稳定的错误编号。 */
    private final String code;

    /** 不包含配置值的中文错误说明。 */
    private final String description;

    /**
     * 定义独立错误编号与中文说明。
     *
     * @param code 错误编号
     * @param description 中文说明
     */
    LocalConfigErrorCode(String code, String description) {
        this.code = code;
        this.description = description;
    }
}
