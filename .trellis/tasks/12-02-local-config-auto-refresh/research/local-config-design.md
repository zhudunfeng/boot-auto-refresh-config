# 研究：本地配置文件热更新方案

- 研究问题：保持 Spring Boot 2.7.14 配置加载语义，实现本地 properties/yml/yaml 保存后自动刷新。
- 范围：当前仓库、用户指定参考项目、Spring 官方版本文档和源码。
- 日期：2026-12-02。

## 项目与参考实现

- `pom.xml:8` 固定 Spring Boot 2.7.14，`pom.xml:27` 固定 Java 8；不升级主框架。
- `boot-auto-refresh-config-core/src/main/java/com/adun/refresh/autorefresh/BootAutoRefreshConfigAutoConfigure.java:9` 只有组件扫描，尚无业务刷新代码。
- `boot-auto-refresh-config-core/src/main/resources/META-INF/spring.factories:1` 是现有自动装配注册入口。
- `boot-auto-refresh-config-example/src/main/resources/application.properties:1` 是用户希望直接编辑保存的源码配置。
- 已使用 `codegraph query Refresh`、`codegraph query Config`、`codegraph files` 检索；当前索引没有可复用刷新逻辑。
- 参考目录：`E:/ideaprojects/springboot-case-examples/auto-refresh-config-example/src/main/java/com/adun/autorefreshconfig/localconfig`。
- 参考 `LocalFileConfigWatcher` 可复用设计：ApplicationReadyEvent 后启动、目录事件加速、轮询兜底、串行刷新、内容指纹防重复、失败继续监听、关闭线程。
- 参考 `LocalConfigPropertySourceRegistry` 不能原样迁入：统一新增高优先级 CompositePropertySource 会改变多目录及多格式覆盖关系；只用 PropertiesPropertySourceLoader 不支持 YAML 与 ConfigData 的文档激活/import 规则。
- 参考 checker 在刷新前更新指纹，失败后删除指纹，下一轮仅补基线，可能把失败变更吞掉。应在成功提交后确认指纹；失败保留旧成功快照。

## 方案比较与选择

1. **参考实现加 YAML loader**：文件监听最简单，但需要自行复刻 profile、文档激活、import、location group、格式覆盖规则，容易偏离启动语义。
2. **推荐：Spring ConfigData 暂存重载 + 原位置提交 + Cloud 刷新**：调用 Boot 公开 applyTo API，在隔离环境先完成解析；使用自定义 ResourceLoader 映射 IDE 源码资源；保持业务环境的非配置属性源顺序；发布 EnvironmentChangeEvent，再执行 RefreshScope.refreshAll。
3. **完全不引入 Cloud、自行实现 Bean 重注入**：需要处理代理、生命周期、@Value 表达式和类型转换、配置集合与构造器绑定等细节，维护成本超过本任务收益。

推荐方案只增加 `spring-cloud-context:3.1.7`，不引入 bootstrap starter、远程配置客户端或 Actuator。官方 `spring-cloud-dependencies:2021.0.8` 将 commons/context 版本锁定在 3.1.7，适合当前 Boot 2.7 版本线；当前项目仅需明确依赖 context，无须额外导入整套云组件。

## 已核实的 Spring API 契约

### ConfigData 重载

- `ConfigDataEnvironmentPostProcessor.applyTo` 公开重载支持 `ConfigurableEnvironment`、`ResourceLoader`、可空 bootstrapContext、additionalProfiles，并支持第五参 `ConfigDataEnvironmentUpdateListener`。
- 该 API 重用标准 ConfigData 处理，优先交给 Spring 解析 `.properties`、`.yml`、`.yaml`、激活文档、profile 与 `spring.config.import`；不要把 YAML loader 返回的所有文档无条件合并。
- 暂存环境先清空自身默认源，再按当前环境顺序复制命令行、系统属性、环境变量、测试等非 ConfigData 属性源；排除旧配置文件属性源，以及指向旧环境的 `configurationProperties` 适配源。
- active/default profiles 采用启动时值；监控参数同样采用启动时值。动态修改 profile 不在本任务范围。若必须严格禁止 profile 改变，可用独立最高优先级的固定 profile 输入并在提交前核对暂存结果。
- `ConfigDataEnvironmentUpdateListener.onPropertySourceAdded(PropertySource, ConfigDataLocation, ConfigDataResource)` 是公开回调，可收集 ConfigData 源和资源。
- `StandardConfigDataResource` **本身是 public**，其 `getResource()`、`getProfile()` **公开**；构造器及 getReference 是包访问。可直接判断类型并取得实际 Resource，无须反射。

### 资源加载器与 IDE 映射

- Boot 2.7.14 `LocationResourceLoader.getResource` 将非 URL 路径补为 file URL 后，统一调用提供的 `ResourceLoader.getResource`。classpath 与正常 file 候选均可记录。
- 通配位置加载先通过自定义 loader 取得父目录，再内部枚举子目录并创建 FileSystemResource；对子文件的访问不能仅靠 getResource 调用记录，应结合 onPropertySourceAdded 回调补充实际文件。
- 推荐针对可定位的 Maven `target/classes` 输出根，推导同模块 `src/main/resources`；存在源码目录时将相同逻辑 classpath 路径的读取映射到源码。其他输出结构可以用显式源码目录配置，不递归扫描整个工作空间。
- 映射必须涵盖 `exists`、可读性、输入流、`getFile/getURI/getURL`、长度、修改时间和 `createRelative`。逻辑路径使用原 resource 的描述，物理操作使用源码文件。
- 映射规则确认后，即使源码文件被删除，也应维持映射并返回不存在；**不能回退到 target/classes 的陈旧副本**，否则删除与重命名无效。
- StandardConfigDataResource.toString 对 FileSystemResource/FileUrlResource 特判，其余使用 resource.toString。classpath 包装资源保留原 getDescription/toString，才能保持配置源身份稳定。
- jar 资源不可编辑，不自动映射其他目录；正式运行监听外置文件。

### 优先级、增加与删除

- 重载后只提交 ConfigData 文件源，保留非文件源，包括 commandLineArgs、systemProperties、systemEnvironment、测试源及程序主动添加的源。
- 对相同名称配置源使用 `MutablePropertySources.replace`，保留位置；新来源按暂存环境的完整 ConfigData 顺序插入原 ConfigData 区域。删除不再存在的旧 ConfigData 源。
- 不把所有重载属性 `addFirst`，否则可能覆盖命令行、系统参数；也不能只 replace 不 remove，否则被删文件的旧值仍留在环境中。
- 多文件、多文档应作为整组候选计算完成后提交；先对照旧环境与暂存环境得到有效值真正变化的 keys，再发布事件。被高优先级参数覆盖的文件内容变化可跳过 Bean 刷新。
- Spring Cloud 3.1.7 的 ConfigDataContextRefresher 会替换/新增源，但没有清除已消失的源，因此单纯调用 ContextRefresher.refresh 不能完整实现本任务删除语义。

## Bean 刷新边界

- 修改 Environment 本身只改变后续 `environment.getProperty()` 的读取结果。
- 发布 `new EnvironmentChangeEvent(context, changedKeys)` 会触发 Cloud 的 ConfigurationPropertiesRebinder，并更新 logging.level 等框架支持项。
- 普通 `@Value` 单例字段只在创建 Bean 时解析；业务类需要 `@RefreshScope`，随后 `refreshScope.refreshAll()` 清除缓存，下次访问重新构造，才能取得新值。建议示例采用独立 `@RefreshScope` 配置业务 Bean，由普通控制器注入代理。
- 普通 JavaBean `@ConfigurationProperties` 可以按 Cloud 官方链路重绑定；rebinder 使用同一个 Bean 实例，执行 destroyBean/initializeBean，缺失字段和原有集合不保证复原到默认值。需要可靠删除/缩短集合语义时使用带刷新作用域的配置 Bean，并通过显式 @Bean 方法创建，避免对 @EnableConfigurationProperties 的作用域注册作错误假设。
- 构造器绑定、不可变 Bean、final 类以及启动时创建的服务器端口/连接池等资源需单独设计生命周期；本任务不承诺刷新这些基础设施。
- Cloud rebinder 的异常会记录至 getErrors 并重新抛出；失败时可以恢复属性源并重新发布回滚事件，但已执行的业务生命周期副作用不可能获得数据库式原子回滚。PRD/文档应只承诺解析失败不提交，以及绑定失败的尽力恢复。

## 失败处理与监听建议

- 使用单个串行任务入口处理文件事件与轮询；目录监听能覆盖编辑器临时文件替换保存。
- 去抖时间建议 200–500ms，轮询建议 1s；最终判据使用内容摘要和存在性，成功后确认快照，失败保留旧快照以便修复后继续刷新。
- watch 监听 create/modify/delete/overflow；overflow 执行全量检查。不存在目录可由轮询发现后注册，关闭时释放 WatchService 和执行器。
- 文件读取或 YAML/properties 解析失败，应发生在暂存环境构建阶段，此时业务 Environment 和 Bean 完全不修改。错误日志记录文件与稳定错误码，不记录完整配置值。
- properties 文件遵循 Spring 原加载器的编码，不用 Properties.load 替代，避免本地重载与启动时编码语义不一致。
- 建议区分参数错误、监听初始化失败、文件读取失败、解析失败、属性源提交/Bean 刷新失败、关闭失败等错误码。

## 推荐验证矩阵

- properties、yml、yaml 分别执行真实写入，确认 Environment、@RefreshScope @Value、可变 ConfigurationProperties 获取新值。
- 默认 profile、显式 active profile、同目录 properties 优先于 YAML、多文档激活过滤、import 文件。
- 命令行覆盖、文件删除后向基础文件/默认值回退、IDE 源码删除不回读陈旧 classes。
- 原子替换、内容相同重复保存、解析非法再修复、轮询兜底、关闭线程、禁用开关。
- 验证完成清除本任务新增测试源文件，保留测试日志和任务验收记录。

## 官方参考（已核实固定版本源码）

以下地址供实现者复核固定版本 API，均为 Spring 官方主仓库或版本文档：

```text
https://raw.githubusercontent.com/spring-projects/spring-boot/v2.7.14/spring-boot-project/spring-boot/src/main/java/org/springframework/boot/context/config/ConfigDataEnvironmentPostProcessor.java
https://raw.githubusercontent.com/spring-projects/spring-boot/v2.7.14/spring-boot-project/spring-boot/src/main/java/org/springframework/boot/context/config/ConfigDataEnvironmentUpdateListener.java
https://raw.githubusercontent.com/spring-projects/spring-boot/v2.7.14/spring-boot-project/spring-boot/src/main/java/org/springframework/boot/context/config/StandardConfigDataLocationResolver.java
https://raw.githubusercontent.com/spring-projects/spring-boot/v2.7.14/spring-boot-project/spring-boot/src/main/java/org/springframework/boot/context/config/LocationResourceLoader.java
https://raw.githubusercontent.com/spring-projects/spring-boot/v2.7.14/spring-boot-project/spring-boot/src/main/java/org/springframework/boot/context/config/StandardConfigDataResource.java
https://raw.githubusercontent.com/spring-cloud/spring-cloud-release/v2021.0.8/spring-cloud-dependencies/pom.xml
https://raw.githubusercontent.com/spring-cloud/spring-cloud-commons/v3.1.7/spring-cloud-context/src/main/java/org/springframework/cloud/context/refresh/ConfigDataContextRefresher.java
https://raw.githubusercontent.com/spring-cloud/spring-cloud-commons/v3.1.7/spring-cloud-context/src/main/java/org/springframework/cloud/context/properties/ConfigurationPropertiesRebinder.java
https://docs.spring.io/spring-cloud-commons/docs/3.1.7/reference/html/#environment-changes
https://docs.spring.io/spring-cloud-commons/docs/3.1.7/reference/html/#refresh-scope
```

## 相关规范

- `AGENTS.md`：中文 PRD、方法/字段注释、关键中文日志、配置中文说明、一错一码、测试源清理。
- `.trellis/spec/backend/index.md` 及其 error-handling/logging/quality/directory-structure 目前为待补模板，以仓库真实代码与 AGENTS.md 为准。
- `.trellis/spec/guides/code-reuse-thinking-guide.md`：先检索复用，避免重复实现配置解析器。
- `.trellis/spec/guides/cross-layer-thinking-guide.md`：完整验证文件→ConfigData→Environment→Bean→业务读取链路。

## 限制与未验证事项

- 本文完成固定版本源码研究；具体 Resource 包装与属性源提交策略仍须由实现任务编译和集成测试证明。
- 支持 Spring 标准本地 ConfigData；第三方远程 ConfigData resolver/bootstrap/decryption 插件不在本次验证范围。
- 本方案不会给任意未标注刷新作用域的 @Value 单例字段自动重新赋值，应在使用文档中明确。
