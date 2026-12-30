# Aster Android

Aster 的原生 Android 客户端，使用 Kotlin 和 Android View。Server、Desktop、Relay 与共享 Rust 协议保留在 [NEO-ASTER-AI/Aster](https://github.com/NEO-ASTER-AI/Aster)，本仓库不包含 Agent 执行内核。

## 构建

需要 JDK 21、Gradle 9.2.1 和项目配置的 Android SDK。

```sh
gradle -p apps/android assembleDebug bundleDebug
```

原生工程位于 `apps/android`，保留深链配对、会话、审批、工作区和终端实现。签名与发布见 [SIGNING](docs/SIGNING.md)。

## 测试

本地完整联调需要先从主仓构建测试 Server：

```sh
git clone https://github.com/NEO-ASTER-AI/Aster .aster-core
cargo build --manifest-path .aster-core/Cargo.toml --locked -p aster-server
mkdir -p target/debug
cp .aster-core/target/debug/aster-server target/debug/aster-server
gradle -p tests/android-jvm --project-cache-dir target/jvm-cache compileViews
python3 tests/mobile_fixture.py jvm
python3 tests/mobile_fixture.py check
```

临时 Android 模拟器流程由 `apps/android/smoke.sh` 和 `tests/android_ui.py` 驱动，只在隔离 CI 环境运行。CI 自动从主仓构建与当前平台匹配的 Server，不依赖主仓中的移动工作流。
