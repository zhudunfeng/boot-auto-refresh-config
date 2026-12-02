# 本地配置自动刷新质量复核

## 复核范围

- 依据当前任务 PRD、`check.jsonl`、`AGENTS.md`、`trellis-check` 和技术研究文档复核。
- 核心内容均位于 `boot-auto-refresh-config-core`；业务演示、接口与测试案例位于 `boot-auto-refresh-config-example`。
- 复核文件到资源加载器、隔离 ConfigData 环境、原位置配置组提交、EnvironmentChangeEvent、配置重绑定与 RefreshScope 的完整调用链。
- 与主代理共享工作区；Maven 构建和真实 jar 验证由主代理统一执行，避免并发构建产物相互影响。

## 已修复问题

### 配置 include/group 可意外派生新的运行环境

- 文件：`boot-auto-refresh-config-core/src/main/java/com/adun/refresh/autorefresh/localconfig/LocalConfigPropertySourceRegistry.java`、`LocalConfigErrorCode.java`。
- 问题：仅冻结 `spring.profiles.active/default` 不能阻止 `spring.profiles.include` 或 group 成员在重载时额外激活环境，与启动时固定环境的契约不符。
- 修复：ConfigData 解析后比较候选环境与启动环境集合；不一致时以独立错误码 `LC009` 拒绝提交，继续使用旧配置。注释说明修改运行环境需重启。

### 已存在 jar 资源可能被其他模块源码错误映射

- 文件：`boot-auto-refresh-config-core/src/main/java/com/adun/refresh/autorefresh/localconfig/LocalConfigResourceLoader.java`。
- 问题：对 jar 资源调用 `getFile()` 失败后进入源码候选搜索，有机会把已经存在且具有类路径优先级的 jar 配置替换成另一个开发目录的同名文件。
- 修复：对于 `exists() && !isFile()` 的类路径资源直接保留原资源；真正不存在的候选仍可从开发源码目录发现，Maven 文件资源仍按原映射处理。

### 启动基线建立期间的保存可能被当成已应用

- 文件：`boot-auto-refresh-config-core/src/main/java/com/adun/refresh/autorefresh/localconfig/LocalFileConfigWatcher.java`。
- 问题：先刷新再取快照时，若保存发生在配置解析之后、快照之前，尚未应用的内容会被确认为基线，后续无法检测这次保存。
- 修复：先发现候选路径，取得刷新前快照，再刷新并取得刷新后快照，仅二者一致时确认成功基线；目录监听注册后统一投递一次串行补查，同时关闭基线建立与监听注册之间的保存窗口。轮询关闭时同样安排补查。

## 复核通过项

- 默认目录与额外本地 ConfigData 导入由 Spring 原生加载器解析，properties/yml/yaml 不维护两套解析逻辑。
- 命令行、系统属性、环境变量和测试源保留；配置组放在原第一个 ConfigData 源的位置，文件删除不保留旧文档属性源。
- 解析失败发生在隔离环境中，不修改业务环境；普通配置绑定失败恢复旧配置源并再次通知 Bean。
- 业务示例使用刷新作用域，能在字段删除后恢复默认值；普通 Value 单例的使用边界在说明中明确。
- 内容指纹使用文件内容和存在性；成功且前后文件稳定才确认，失败不丢弃成功快照。
- WatchService 监听目录创建、修改、删除，所有事件合并到串行检查；目录失效后可重新注册，缺失路径监听最近现有父目录。
- 启动参数在监听器构造时冻结，ApplicationReadyEvent 过滤父子容器重复事件。
- destroy 关闭 WatchService 并停止执行器，等待中的 take 会正常退出。
- 生产方法、字段、配置参数有中文注释；关键日志为中文，不打印配置值；异常使用稳定错误编号。
- core 使用普通依赖 jar；example 使用可执行 jar。

## 范围限制

- 当前实现将标准 Boot ConfigData 连续区间整体替换为一个配置组。若应用自定义逻辑主动把非 ConfigData 属性源插在多个 ConfigData 源之间，组内折叠不保留该交错位置。常规 Boot 与高优先级程序属性源不受影响。主代理已确认此复杂交错场景不扩展支持，应在最终技术契约说明。
- 绑定失败恢复属于尽力恢复，不承诺 Bean 生命周期外部副作用的事务回滚；普通原实例 ConfigurationProperties 的字段删除和集合缩短按官方重绑定限制处理，需要完整重建语义时使用刷新作用域。
- 不改变端口、连接池等启动基础设施，不监听 jar 内部资源的原地编辑。

## 验证

- `git diff --check`：通过，仅提示工作区 LF/CRLF 转换。
- `python -X utf8 -m py_compile boot-auto-refresh-config-example/scripts/verify_local_config.py`：通过。
- Maven 编译与类型检查、打包、生命周期临时测试：主代理统一执行的 `mvn package` 已于 2026-12-02 09:59:20 成功，重新编译 core 的 7 个源文件；2 项测试通过，0 失败、0 错误。
- 真实保存到 HTTP 响应验证由主代理统一执行，最终结果以本任务 `validation.md` 和集成验证日志为准。
- 复核期间发现临时生命周期测试错误断言其他缓存 Spring 上下文的监听线程已退出；主代理已改为只追踪本次新建线程，本次 Maven package 复验通过。
- 当前未遗留需要产品决定的核心阻断项；新增临时测试源与 Python 缓存由主代理在完成验证后清理。
