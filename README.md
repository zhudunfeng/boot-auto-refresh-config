# 本地配置自动刷新

保存本地 `.properties`、`.yml`、`.yaml` 后，自动重载配置并刷新业务 Bean，无需重启服务。

| 模块 | 内容 |
| --- | --- |
| `boot-auto-refresh-config-core` | 自动装配、目录监听、轮询兜底、开发资源映射、配置重载、Bean 刷新、中文日志与独立错误码 |
| `boot-auto-refresh-config-example` | 业务配置示例、验证接口、真实文件保存集成测试脚本 |

当前使用 Java 8、Spring Boot 2.7.14、Spring Cloud Context 3.1.7。无需配置中心或手动调用刷新接口。

## 在 IDE 中验证

1. 启动 example 模块的 `BootAutoRefreshConfigExampleApplication`。
2. 访问 `http://localhost:9002/example/config`。
3. 修改 `boot-auto-refresh-config-example/src/main/resources/application.properties` 中的 `example.message`、`example.enabled`、`example.items` 并保存。
4. 再次访问接口，查看更新后的值。

接口示例：

```json
{
  "environmentMessage": "Hello local config",
  "valueMessage": "Hello local config",
  "propertiesMessage": "Hello local config",
  "enabled": true,
  "items": ["alpha", "beta"]
}
```

Maven 以 `target/classes` 运行时，组件自动映射同模块 `src/main/resources`，直接读取保存后的源码资源，不需要再次编译，也不改写编译目录。无法发现源码目录时，监听运行时实际加载的文件。

## 在其他服务中使用 core

引入 core 依赖即可自动装配：

```xml
<dependency>
    <groupId>com.adun.refresh</groupId>
    <artifactId>boot-auto-refresh-config-core</artifactId>
    <version>1.0.0</version>
</dependency>
```

业务服务使用 `@Value` 时，在服务类上添加 `@RefreshScope`，其他 Bean 通过 Spring 注入该服务：

```java
@Service
@RefreshScope
public class MessageService {

    /** 业务提示语，删除配置时使用默认内容。 */
    @Value("${example.message:default message}")
    private String message;

    /** 获取本次调用生效的业务提示语。 */
    public String getMessage() {
        return message;
    }
}
```

业务 `@ConfigurationProperties` 示例见 `ExampleProperties`。普通可变配置对象通过 Spring Cloud 重新绑定；需要删除字段后恢复默认值、清空或缩短集合时，使用示例中的 `@Component + @RefreshScope + @ConfigurationProperties` 组合。

## YAML、环境配置和额外文件

可以使用 `application.yml` 或 `application.yaml`：

```yaml
example:
  # 业务提示语。
  message: 保存后立即生效
  # 业务功能开关。
  enabled: true
  # 业务项目列表。
  items:
    - alpha
    - beta
```

使用 Spring Boot 原生规则加载配置：激活的 `application-{profile}.*` 覆盖基础配置；同目录下 `.properties` 优先于 YAML；命令行参数、系统属性等原有高优先级配置仍然优先。多文档 YAML 的 `spring.config.activate.on-profile` 以及本地 `spring.config.import` 也由原生配置加载器处理。

额外配置通过标准配置导入声明，监听器会跟踪这些本地文件：

```properties
# 额外业务配置文件，optional 表示允许文件启动时尚不存在。
spring.config.import=optional:file:./config/business.yaml
```

激活环境通过启动参数指定，例如 `--spring.profiles.active=dev`。激活环境和监听参数在启动时确定，修改这些参数需要重启。运行中修改 `spring.profiles.include` 或 profile group 导致激活环境变化时，记录 `LC009` 并保留上次有效配置。

## 打包运行

在项目根目录执行：

```shell
mvn clean package
java -jar boot-auto-refresh-config-example/target/boot-auto-refresh-config-example-1.0.0.jar
```

在启动进程的工作目录创建 `config/application.properties`、`config/application.yml` 或 `config/application.yaml`，按上面的业务配置示例填写。保存外置配置后，访问 `/example/config` 验证。也可以用 `--spring.config.additional-location=optional:file:其他目录/` 添加外置目录。

jar 内嵌资源不能直接保存修改，打包运行时使用外置配置文件。core 产物是普通依赖 jar，example 产物是 Spring Boot 可执行 jar。

## 监听参数

| 配置项 | 默认值 | 中文解释 |
| --- | --- | --- |
| `local-config.enabled` | `true` | 是否启用本地配置热更新 |
| `local-config.poll-interval` | `1000` | 文件内容轮询间隔，单位毫秒；设置为 `0` 时只使用目录事件 |
| `local-config.watch-enabled` | `true` | 是否启用目录事件监听；网络盘等场景可关闭并保留轮询 |
| `local-config.watch-delay` | `200` | 保存事件防抖时间，单位毫秒，用于合并连续保存与原子替换 |

默认保存后约 200 毫秒开始刷新，具体耗时取决于 Bean 重建过程；事件丢失时由轮询兜底。配置内容没有变化时跳过刷新。不能同时关闭目录监听和轮询。

解析非法的 YAML/properties 时保留上次有效配置，修复文件并保存后会继续刷新。Bean 绑定失败时尝试恢复旧配置；业务 Bean 自身生命周期中的外部副作用不具备事务回滚保证。日志记录变更键与错误码，不打印业务配置值。

`@RefreshScope` Bean 在下次调用时重新创建，普通单例中的 `@Value` 字段不会自动重新注入。服务端口、数据源、线程池等在启动时创建的基础设施，需要组件自身支持刷新或重启应用。

配置优先级支持 Spring Boot 标准的连续配置块。应用若自行在多个 ConfigData 属性源之间插入其他属性源，需要单独适配该自定义顺序。

## 运行测试案例

集成验证脚本保存在 example 模块，使用 Python 3.10 及以上版本的标准库，无需安装第三方 Python 包。先完成 Maven 打包，再执行：

```shell
python -X utf8 boot-auto-refresh-config-example/scripts/verify_local_config.py
```

脚本启动独立示例进程，写入临时配置文件，访问真实 HTTP 接口，验证：

- properties、yml、yaml 保存更新及轮询兜底。
- 编辑器原子替换、重复内容保存去重、文件删除和重新创建。
- profile 覆盖、多文档 YAML 环境隔离、配置删除后的默认值回退。
- 非法 YAML 保留旧值、修复后继续生效。
- 命令行优先级、关闭刷新开关。
- 新文件、可选导入文件和缺失目录的后续创建。
- 同目录格式优先级、拒绝运行中切换环境及修复恢复。
- 源码资源保存后生效、删除时不会回读陈旧编译副本。

验证进程和临时目录会自动清理，脚本不会修改项目中的业务配置文件。
