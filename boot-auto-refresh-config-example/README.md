# 本地配置刷新测试案例

本模块用于演示和验证 `boot-auto-refresh-config-core`，全部刷新机制由 core 提供。

启动 `BootAutoRefreshConfigExampleApplication`，保存 `src/main/resources/application.properties`，然后访问 `http://localhost:9002/example/config`。

| 测试案例 | 文件 | 预期结果 |
| --- | --- | --- |
| Environment 实时读取 | `controller/ExampleConfigController.java` | `environmentMessage` 返回最新值 |
| Value 注入刷新 | `service/ExampleMessageService.java` | `valueMessage` 返回重新注入后的值 |
| 配置对象刷新 | `config/ExampleProperties.java` | `propertiesMessage`、`enabled`、`items` 返回新值，删除后恢复默认值 |
| 自动化集成验证 | `scripts/verify_local_config.py` | 独立进程实际保存三种格式配置并校验 HTTP 响应 |

在项目根目录执行：

```shell
mvn clean package
python -X utf8 boot-auto-refresh-config-example/scripts/verify_local_config.py
```

完整配置参数、YAML 示例和使用限制见项目根目录 `README.md`。
