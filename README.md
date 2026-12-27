# EhBinder

EhBinder 是面向 Android 的画廊归档工具。它从 [EhViewer Revived](https://github.com/Hycnyl/EhViewer-Revived) 接收分享，使用独立的站点会话。书库和阅读交给 [Mihon](https://github.com/mihonapp/mihon) 或其他支持 CBZ 的阅读器。

## 从源码构建

在 Linux x86_64 上使用 JDK 21 和 Python 3.11 以上版本。配置好 `JAVA_HOME`、`ANDROID_HOME`、Android SDK 命令行工具和 rustup 后，在仓库根目录运行以下命令。

```sh
sdkmanager "platform-tools" "platforms;android-37.2" "build-tools;37.0.0" "build-tools;36.0.0" "ndk;30.0.16248370"
rustup toolchain install 1.94.0 --profile minimal --component rustfmt --target aarch64-linux-android,armv7-linux-androideabi,i686-linux-android,x86_64-linux-android
cargo test --locked --manifest-path native/Cargo.toml
./gradlew :app:testDebugUnitTest :app:assembleDebug -PbuildAbis=x86_64
./gradlew :app:assembleRelease
```

不指定 `buildAbis` 时构建四种架构和通用包。Debug 的应用 ID 带 `.debug`，可与正式版共存。仅供 x86_64 模拟器使用的调试构建可按上例限制架构。Gradle Wrapper 9.8.2、AGP 9.5.0、Kotlin 2.4.21，其他组件见 [版本目录](gradle/libs.versions.toml) 与 [Cargo.lock](native/Cargo.lock)。Rust 直接使用 NDK 交叉链接，不需要另装 CMake 或 cargo-ndk。

应用最低 Android 8.0，目标 Android 16。Gradle 输出位于 `app/build/outputs/apk/`，Release 构建默认未签名。开发、测试与签名约定见 [AGENT.md](AGENT.md)。

## 许可

项目采用 [GPL-3.0-or-later](LICENSE)。保留上游版权、[Apache-2.0 条款](LICENSE-APACHE) 和 [来源与改造记录](NOTICE)。EhBinder 与站点及阅读器没有隶属关系。
