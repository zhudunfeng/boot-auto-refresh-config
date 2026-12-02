"""启动真实示例应用，通过保存配置文件和访问 HTTP 接口验证热更新。"""

from __future__ import annotations

import argparse
import json
import os
from pathlib import Path
import shutil
import socket
import subprocess
import tempfile
import time
from typing import Any
from urllib.error import URLError
from urllib.request import urlopen


class RunningExample:
    """管理单次验证使用的独立示例进程与临时配置目录。"""

    def __init__(self, jar: Path, directory: Path, arguments: list[str] | None = None,
                 classpath: Path | None = None) -> None:
        """使用临时目录中的配置启动示例，所有监听参数均由本次验证指定。"""
        # 临时工作目录和日志只属于当前验证进程。
        self.directory: Path = directory
        self.log_path: Path = directory / "application.log"
        self.log_file: Any = self.log_path.open("w", encoding="utf-8")
        with socket.socket() as listener:
            listener.bind(("127.0.0.1", 0))
            # 使用空闲端口，避免影响开发者已经启动的服务。
            self.port: int = listener.getsockname()[1]
        java_home = os.environ.get("JAVA_HOME", "")
        java = Path(java_home) / "bin" / ("java.exe" if os.name == "nt" else "java")
        executable = str(java) if java.is_file() else shutil.which("java")
        if executable is None:
            raise RuntimeError("VERIFY-001：找不到 Java，请设置 JAVA_HOME 或 PATH")
        command = [executable]
        if classpath is None:
            command.extend(["-jar", str(jar)])
        else:
            # PropertiesLauncher 加入独立的开发资源目录，真实验证源码映射而不改项目文件。
            command.extend([f"-Dloader.path={classpath.as_posix()}/", "-cp", str(jar),
                            "org.springframework.boot.loader.PropertiesLauncher"])
        defaults = [
            f"--server.port={self.port}",  # 随机独立服务端口。
            "--server.address=127.0.0.1",  # 仅供本机验证接口使用。
            f"--spring.config.location=optional:file:{directory.as_posix()}/",  # 临时配置位置。
            "--local-config.poll-interval=150",  # 缩短轮询兜底间隔，单位毫秒。
            "--local-config.watch-delay=80",  # 合并一次保存的重复事件，单位毫秒。
        ]
        overrides = arguments or []
        override_keys = {argument.split("=", 1)[0] for argument in overrides}
        # 同名命令行参数会被 Spring 拼成列表，覆盖默认参数时必须先移除旧值。
        command.extend(argument for argument in defaults if argument.split("=", 1)[0] not in override_keys)
        command.extend(overrides)
        # Windows 子进程隐藏窗口，日志统一写入验证专用文件。
        self.process: subprocess.Popen[str] = subprocess.Popen(
            command, cwd=directory, stdout=self.log_file, stderr=subprocess.STDOUT,
            text=True, creationflags=subprocess.CREATE_NO_WINDOW if os.name == "nt" else 0,
        )

    def current(self) -> dict[str, Any]:
        """读取真实 HTTP 接口中的当前配置。"""
        with urlopen(f"http://127.0.0.1:{self.port}/example/config", timeout=2) as response:
            return json.load(response)

    def expect(self, expected: dict[str, Any], timeout: float = 15.0) -> dict[str, Any]:
        """等待三种配置读取方式达到预期，失败时附带应用日志便于定位。"""
        deadline = time.monotonic() + timeout
        actual: dict[str, Any] = {}
        while time.monotonic() < deadline:
            if self.process.poll() is not None:
                raise AssertionError("VERIFY-002：示例进程提前退出\n" + self.logs())
            try:
                actual = self.current()
                if all(actual.get(key) == value for key, value in expected.items()):
                    return actual
            except (URLError, OSError, json.JSONDecodeError):
                pass
            time.sleep(0.05)
        raise AssertionError(f"VERIFY-003：配置未达到预期 {expected}，实际 {actual}\n{self.logs()}")

    def expect_message(self, message: str) -> None:
        """同时校验环境、Value 注入和配置对象读取到相同提示语。"""
        self.expect({"environmentMessage": message, "valueMessage": message,
                     "propertiesMessage": message})

    def logs(self) -> str:
        """读取本次验证的应用日志。"""
        self.log_file.flush()
        return self.log_path.read_text(encoding="utf-8", errors="replace")

    def close(self) -> None:
        """结束本次验证进程并释放日志文件。"""
        self.process.terminate()
        try:
            self.process.wait(timeout=10)
        except subprocess.TimeoutExpired:
            self.process.kill()
            self.process.wait(timeout=5)
        self.log_file.close()


def content(extension: str, message: str, enabled: bool = True) -> str:
    """生成带中文参数解释的三种格式业务配置。"""
    if extension == "properties":
        return (f"# 业务提示语。\nexample.message={message}\n"
                f"# 业务开关。\nexample.enabled={str(enabled).lower()}\n"
                "# 业务项目列表。\nexample.items=one,two\n")
    return ("example:\n  # 业务提示语。\n" + f"  message: {message}\n"
            + f"  # 业务开关。\n  enabled: {str(enabled).lower()}\n"
            + "  # 业务项目列表。\n  items: [one, two]\n")


def verify_formats(jar: Path, root: Path) -> None:
    """验证三种格式的修改、原子替换、删除恢复默认值和重复保存去重。"""
    for extension in ("properties", "yml", "yaml"):
        directory = root / extension
        directory.mkdir()
        file = directory / f"application.{extension}"
        file.write_text(content(extension, "initial"), encoding="utf-8")
        arguments = ["--local-config.watch-enabled=false"] if extension == "yaml" else []
        if extension == "properties":
            arguments = ["--local-config.poll-interval=0"]
        app = RunningExample(jar, directory, arguments)
        try:
            app.expect_message("initial")
            file.write_text(content(extension, "updated", False), encoding="utf-8")
            app.expect_message("updated")
            app.expect({"enabled": False, "items": ["one", "two"]})
            replacement = directory / "saved.tmp"
            replacement.write_text(content(extension, "atomic"), encoding="utf-8")
            os.replace(replacement, file)
            app.expect_message("atomic")
            # 内容不变时不应产生新一轮刷新事件。
            time.sleep(0.35)
            before = app.logs()
            file.write_text(content(extension, "atomic"), encoding="utf-8")
            time.sleep(0.45)
            if app.logs() != before:
                raise AssertionError(f"VERIFY-004：{extension} 相同内容重复保存产生了额外日志")
            file.unlink()
            app.expect_message("default message")
            app.expect({"enabled": False, "items": []})
            file.write_text(content(extension, "recreated"), encoding="utf-8")
            app.expect_message("recreated")
            print(f"通过：{extension} 修改、原子保存、重复保存、删除及重建")
        finally:
            app.close()


def verify_profiles_and_recovery(jar: Path, root: Path) -> None:
    """验证多文档环境隔离、配置优先级、非法文件保留旧值以及修复重试。"""
    directory = root / "profiles"
    directory.mkdir()
    base = directory / "application.yml"
    base.write_text(content("yml", "base"), encoding="utf-8")
    profile = directory / "application-dev.yaml"
    profile.write_text(content("yaml", "dev") + "---\nspring:\n  config:\n    activate:\n"
                       "      # 本文档只在生产环境激活。\n      on-profile: prod\n"
                       "example:\n  # 生产环境提示语，开发环境不可读取。\n  message: production\n",
                       encoding="utf-8")
    app = RunningExample(jar, directory, ["--spring.profiles.active=dev"])
    try:
        app.expect_message("dev")
        base.write_text(content("yml", "base-updated", False), encoding="utf-8")
        time.sleep(0.45)
        app.expect_message("dev")
        profile.unlink()
        app.expect_message("base-updated")
        base.write_text("example: [unfinished", encoding="utf-8")
        time.sleep(0.5)
        app.expect_message("base-updated")
        base.write_text(content("yml", "recovered"), encoding="utf-8")
        app.expect_message("recovered")
        print("通过：激活环境覆盖、多文档隔离、删除回退、非法 YAML 后恢复")
    finally:
        app.close()


def verify_priority_and_disabled(jar: Path, root: Path) -> None:
    """验证命令行参数优先以及关闭开关后不再刷新。"""
    for disabled in (False, True):
        directory = root / ("disabled" if disabled else "priority")
        directory.mkdir()
        file = directory / "application.properties"
        file.write_text(content("properties", "initial"), encoding="utf-8")
        arguments = ["--local-config.enabled=false"] if disabled else ["--example.message=command-line"]
        app = RunningExample(jar, directory, arguments)
        try:
            app.expect_message("initial" if disabled else "command-line")
            file.write_text(content("properties", "updated", False), encoding="utf-8")
            time.sleep(0.55)
            app.expect_message("initial" if disabled else "command-line")
            app.expect({"enabled": disabled})
            print("通过：禁用热更新" if disabled else "通过：命令行参数优先级")
        finally:
            app.close()


def verify_new_files_and_imports(jar: Path, root: Path) -> None:
    """验证启动时尚不存在的配置文件、导入文件和目录能够被后续检测。"""
    directory = root / "new-files"
    directory.mkdir()
    file = directory / "application.properties"
    imported = directory / "nested/extra.yaml"
    file.write_text(content("properties", "base")
                    + "# 额外导入文件允许暂时不存在，稍后创建仍应生效。\n"
                    + f"spring.config.import=optional:file:{imported.as_posix()}\n", encoding="utf-8")
    app = RunningExample(jar, directory)
    try:
        app.expect_message("base")
        imported.parent.mkdir()
        imported.write_text(content("yaml", "import-created"), encoding="utf-8")
        app.expect_message("import-created")
        imported.unlink()
        app.expect_message("base")
        file.unlink()
        app.expect_message("default message")
        yaml_file = directory / "application.yml"
        yaml_file.write_text(content("yml", "new-format"), encoding="utf-8")
        app.expect_message("new-format")
        print("通过：新增格式文件、缺失目录与可选导入文件的创建及删除")
    finally:
        app.close()


def verify_format_priority_and_profile_freeze(jar: Path, root: Path) -> None:
    """验证同目录格式优先级，并拒绝运行中通过环境包含配置切换业务环境。"""
    directory = root / "format-priority"
    directory.mkdir()
    properties = directory / "application.properties"
    yaml = directory / "application.yml"
    properties.write_text(content("properties", "properties-win"), encoding="utf-8")
    yaml.write_text(content("yml", "yaml-base"), encoding="utf-8")
    (directory / "application-prod.yml").write_text(content("yml", "prod"), encoding="utf-8")
    app = RunningExample(jar, directory)
    try:
        app.expect_message("properties-win")
        yaml.write_text(content("yml", "yaml-updated"), encoding="utf-8")
        time.sleep(0.45)
        app.expect_message("properties-win")
        properties.unlink()
        app.expect_message("yaml-updated")
        yaml.write_text(content("yml", "rejected") + "spring:\n  profiles:\n"
                        "    # 运行中新增包含环境需要重启，本次刷新必须拒绝。\n    include: prod\n",
                        encoding="utf-8")
        time.sleep(0.55)
        app.expect_message("yaml-updated")
        if "LC009" not in app.logs():
            raise AssertionError("VERIFY-007：运行中派生环境变化没有记录独立错误码")
        yaml.write_text(content("yml", "profile-recovered"), encoding="utf-8")
        app.expect_message("profile-recovered")
        print("通过：同目录格式优先级、拒绝动态切换环境及修复恢复")
    finally:
        app.close()


def verify_ide_resources(jar: Path, root: Path) -> None:
    """验证开发目录映射，直接保存源码资源且不依赖重新编译。"""
    directory = root / "ide"
    source = directory / "src/main/resources"
    compiled = directory / "target/classes"
    source.mkdir(parents=True)
    compiled.mkdir(parents=True)
    source_file = source / "application.properties"
    compiled_file = compiled / "application.properties"
    initial = content("properties", "ide-initial")
    source_file.write_text(initial, encoding="utf-8")
    compiled_file.write_text(initial, encoding="utf-8")
    app = RunningExample(jar, directory, ["--spring.config.location=optional:classpath:/"], compiled)
    try:
        app.expect_message("ide-initial")
        source_file.write_text(content("properties", "ide-saved"), encoding="utf-8")
        app.expect_message("ide-saved")
        source_file.unlink()
        app.expect_message("default message")
        if compiled_file.read_text(encoding="utf-8") != initial:
            raise AssertionError("VERIFY-005：热更新不应改写编译输出目录")
        print("通过：源码资源直接保存与删除，无需重新编译")
    finally:
        app.close()


def main() -> None:
    """从已构建的示例 jar 运行全部真实文件保存验证。"""
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jar", type=Path, default=Path(__file__).resolve().parents[1]
                        / "target/boot-auto-refresh-config-example-1.0.0.jar",
                        help="已构建的 Spring Boot 示例可执行 jar 路径")
    options = parser.parse_args()
    jar = options.jar.resolve()
    if not jar.is_file():
        raise FileNotFoundError(f"VERIFY-006：示例 jar 不存在，请先在项目根目录执行 mvn package：{jar}")
    with tempfile.TemporaryDirectory(prefix="local-config-verification-") as temporary:
        root = Path(temporary)
        verify_formats(jar, root)
        verify_profiles_and_recovery(jar, root)
        verify_priority_and_disabled(jar, root)
        verify_new_files_and_imports(jar, root)
        verify_format_priority_and_profile_freeze(jar, root)
        verify_ide_resources(jar, root)
    print("全部本地配置热更新验证通过，临时进程与文件已清理。")


if __name__ == "__main__":
    main()
