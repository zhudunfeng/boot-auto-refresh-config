# 本地配置热更新验收记录

验证日期：2026-12-02，Asia/Shanghai。

## 结果

全部验收标准通过。核心实现位于 `boot-auto-refresh-config-core`，可运行示例和自动化集成验证脚本位于 `boot-auto-refresh-config-example`。

## 构建与测试

- `mvn -B clean package`：通过，最终保留的现有测试 1 项，失败 0 项、错误 0 项；core 产出普通依赖 jar，example 产出可执行 jar。
- 临时 `LocalConfigLifecycleVerificationTests`：验证普通 `@ConfigurationProperties` 原实例重绑定、非法整数类型绑定回退、修复后继续刷新、上下文关闭后停止本次监听线程，全部通过。已按用户约定清除该新增测试源文件，并以 clean package 清除其编译产物。
- `python -X utf8 boot-auto-refresh-config-example/scripts/verify_local_config.py`：全部场景通过；完整链路已在 Java 11 运行，并以 Java 8 `1.8.0_351` 对最终构建产物重新运行全部场景通过。
- `git diff --check`：通过。
- Python 脚本语法检查：通过；生成的缓存文件已清理。
- CodeGraph 已同步新代码索引，并通过 `codegraph query LocalFileConfigWatcher` 确认可检索。

## 实际文件保存到 HTTP 响应验证

| 场景 | 断言 | 结果 |
| --- | --- | --- |
| properties | 只用目录事件、停用轮询，三种读取方式同步更新 | 通过 |
| yml | 目录事件和轮询共同工作，三种读取方式同步更新 | 通过 |
| yaml | 关闭目录事件，仅使用轮询仍然更新 | 通过 |
| 修改与原子保存 | 内容覆盖、临时文件替换均更新 | 通过 |
| 相同内容保存 | 不重复刷新，不新增业务刷新日志 | 通过 |
| 删除及重新创建 | 三种格式删除后回默认值，重建后再次生效 | 通过 |
| scoped 配置对象 | 删除后布尔值恢复 false，列表恢复空列表 | 通过 |
| 激活环境 | dev 覆盖基础文件，删除 dev 后回基础文件 | 通过 |
| YAML 多文档 | prod 文档在 dev 环境中不生效 | 通过 |
| 非法 YAML | 保留旧值，修复后继续刷新 | 通过 |
| 命令行参数 | 文件更新后命令行覆盖值仍然优先 | 通过 |
| 禁用开关 | local-config.enabled=false 时保存不会改变值 | 通过 |
| 缺失导入路径 | 可选文件和目录后续创建后被发现，删除后回退 | 通过 |
| 新格式文件 | 删除 properties 后新增 yml 能继续生效 | 通过 |
| 同目录格式优先级 | properties 优先于 yml，删除后回 yml | 通过 |
| 固定 profile | include 引入新环境时 LC009 拒绝，修复后恢复 | 通过 |
| 开发资源映射 | 保存源码资源生效，删除不回读旧 classes，classes 不被改写 | 通过 |

每个进程使用独立临时配置目录和空闲 HTTP 端口；脚本在结束时关闭进程并清理临时目录，不改项目示例配置。

## 交付内容

- core：自动装配、监听参数、错误码/异常、资源映射、属性源刷新和文件监听。
- example：`ExampleProperties`、`ExampleMessageService`、`ExampleConfigController`、带中文解释的示例配置、`scripts/verify_local_config.py`。
- 中文根 README 和 example README。
- Trellis 中文 PRD、技术研究、质量复核与本记录；新增 `.trellis/spec/backend/local-config-refresh.md` 固化契约。
- 完整本机构建和集成验证日志保存在 `boot-auto-refresh-config-example/target/verification/`，该目录为构建产物，不纳入版本管理。

## 已明确的生效范围

- `@Value` 业务单例需要 `@RefreshScope`；普通配置对象按 Spring Cloud 原实例重绑定语义工作，可靠字段删除和集合缩短使用刷新作用域。
- 监听参数和激活环境在启动时确定；端口、数据源等已初始化基础设施需要组件自身支持刷新或重启。
- jar 内部资源不可原地编辑，打包运行使用外置文件。
- 保持 Spring Boot 标准连续 ConfigData 配置块位置；应用自行在多个文件源之间交错插入其他属性源的特殊顺序需要单独适配。
- 解析失败不提交，绑定失败尽力恢复，不对 Bean 生命周期的外部副作用承诺事务回滚。
