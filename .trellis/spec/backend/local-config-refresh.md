# Local Configuration Refresh Contract

## 1. Scope / Trigger

Applies to local ConfigData reloads in `boot-auto-refresh-config-core` and integration examples in `boot-auto-refresh-config-example`. Runtime: Java 8, Spring Boot 2.7.14, Spring Cloud Context 3.1.7.

All handwritten methods and constructors require Chinese comments. All configuration fields require Chinese explanations. Log lifecycle, successful refreshes and failures in Chinese; do not log configuration values.

## 2. Signatures

- `LocalConfigPropertySourceRegistry.refresh(): Set<String>` loads and installs ConfigData, returning keys whose effective values changed.
- `LocalConfigPropertySourceRegistry.getWatchedPaths(): Set<Path>` returns discovered local paths, including missing optional files.
- `LocalFileConfigWatcher.start()/checkNow()/destroy(): void` manages discovery, detection and lifecycle cleanup.
- `GET /example/config` demonstrates Environment, scoped Value injection and scoped configuration properties.

## 3. Contracts

- Core owns all reusable loading, watching and refreshing code. Example owns demonstrations and verification scripts.
- Delegate properties/YAML parsing, multi-document activation, profiles and imports to `ConfigDataEnvironmentPostProcessor.applyTo` in an isolated environment.
- Keep command-line, system, environment and test property sources above the original Boot ConfigData block. Replace the local configuration group at that block's position, removing deleted sources.
- Maven development resources map `target/classes` to the same module's `src/main/resources`. A deleted source file must remain absent, without falling back to a stale compiled file. Existing jar resources retain classpath precedence.
- Publish `EnvironmentChangeEvent`, then call `RefreshScope.refreshAll()`. Plain singleton Value fields require `@RefreshScope` for new injection.
- Plain mutable configuration properties follow Cloud rebinding semantics. Reliable deletion/default restoration and collection shrinking require scoped beans, as shown in `ExampleProperties`.
- Listener settings are frozen at startup: enabled=true, poll-interval=1000ms, watch-enabled=true, watch-delay=200ms. Intervals cannot be negative, and both detection channels cannot be disabled simultaneously.
- Confirm file content fingerprints only after reload succeeds. If files change during reload, schedule another check rather than accepting content that was not applied.
- Parse failures do not modify the live environment. Bean binding failures trigger best-effort rollback; lifecycle side effects are not transactional.

## 4. Validation & Error Matrix

| Condition | Code / behavior |
| --- | --- |
| Invalid listener settings | LC001 |
| Resource discovery failure | LC002 |
| Snapshot read failure | LC003 |
| ConfigData parsing failure | LC004; retain last valid environment |
| Bean refresh/binding failure | LC005; attempt rollback |
| Watch service failure | LC006; polling fallback if enabled |
| Directory registration failure | LC007 |
| Rollback binding failure | LC008 |
| Included/group profiles change the startup environment set | LC009; restart required, retain previous sources |

Every distinct operational failure must have its own stable code in `LocalConfigErrorCode`.

## 5. Good / Base / Bad Cases

- Good: saving a profile YAML file updates effective business values; deleting it restores base values.
- Base: an unchanged save does not rebind beans; a command-line override remains effective after a file changes.
- Bad: malformed YAML preserves prior values; fixing the same file allows subsequent refreshes.
- Lifecycle: closing a context stops that context's watcher and executor, without assuming other application contexts have stopped.

## 6. Tests Required

Run `mvn clean package`, then `python -X utf8 boot-auto-refresh-config-example/scripts/verify_local_config.py`.

The retained script starts real application processes and checks properties/yml/yaml, atomic saves, deletion/recreation, profile precedence, document filtering, invalid-file recovery, command-line precedence, disabled refresh, imports and development source mapping. Check ordinary property rebinding, rollback and thread shutdown with temporary tests when changing lifecycle code.

Per project policy, remove newly generated temporary unit-test classes after verification; keep the pre-existing tests and the example's repeatable integration script. Record outcomes in the task validation document.

## 7. Wrong vs Correct

Wrong: load all YAML documents manually, add a global source with `addFirst`, accept a fingerprint before parsing, or fall back from a deleted source file to its compiled copy.

Correct: reload native ConfigData in staging, preserve the Boot configuration block position, notify beans only for effective changes, accept only successfully applied stable snapshots, and retain explicit source mappings after deletion.
