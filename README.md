# EhBinder

[下载正式版](https://github.com/Hycnyl/EhBinder/releases/latest) · [更新说明](releases/v1.0.1.md) · [Android 检查](https://github.com/Hycnyl/EhBinder/actions/workflows/build.yml) · [维护约定](AGENT.md)

把 [EhViewer Revived](https://github.com/Hycnyl/EhViewer-Revived) 分享的画廊或本地 ZIP、CBZ 整理成 [Mihon](https://github.com/mihonapp/mihon) 书库里独立的一本作品。EhBinder 使用自己的登录会话、任务数据库和暂存目录，不写入阅读器数据库。

<p align="center">
  <img src="art/account.png" alt="下载管理、图片配额和余额" width="23%">
  <img src="art/archive-options.png" alt="本机 ZIP 与 H@H 的双栏报价" width="23%">
  <img src="art/batch.png" alt="批量处理与书库选择" width="23%">
  <img src="art/review.png" alt="缩略图页序校对，浅色主题" width="23%">
</p>

截图使用模拟账户和报价。另见[登录前的下载管理](art/downloads.png)、[语言与外观设置](art/settings.png)和[彩色及单色主题图标](art/icons.png)。

## 安装与使用

要求 Android 8.0 或更高版本。首次安装可选 [通用 APK](https://github.com/Hycnyl/EhBinder/releases/download/v1.0.1/EhBinder-1.0.1-universal.apk) 或 [arm64-v8a APK](https://github.com/Hycnyl/EhBinder/releases/download/v1.0.1/EhBinder-1.0.1-arm64-v8a.apk)。发布页还提供 armeabi-v7a、x86_64 和 x86 包。每台设备只需安装一份，后续直接覆盖升级。

1. 在 Mihon 设置好书库位置。打开 EhBinder 的「批量处理」，选择该位置下的 **`local` 文件夹本身**。如尚不存在，可在系统文件选择器中新建。授予读写权限。
2. 在「下载管理」登录独立账户。从 Revived 分享画廊，或点击「添加画廊」输入完整链接或 GID 和 Token。选择原图或重采样，核对站点、容量和当次费用，确认后才会申请下载。
3. 归档完成后在 Mihon 的本地图源刷新，再将作品加入书库。也可以在任务卡点击「查看成品」，交给支持 CBZ 的阅读器打开。

| 需求 | 操作 |
| --- | --- |
| 仅下载 | 确认前关闭「下载后自动处理」。随后可从任务菜单导出原始 ZIP，或转入批量处理。 |
| 仅处理 | 未登录也可使用「批量处理」多选本地 ZIP 或 CBZ，选中后点「开始」。外部原件始终保留。 |
| 校对 | 遇到页码、页数或资料冲突，打开「校对」，长按图片拖动，或移至首尾。只有已核实的缺页才应启用保留站点页码。 |
| 补全资料 | 本地任务可手动补充链接或 GID 和 Token。站点资料暂缺时可单独重试，也可以确认使用现有资料。 |
| 恢复 | 直链失效或申请结果不明确时，先「核实原申请」。**再次申请可能重复扣费**。书库授权失效时，重新选择目录并重试处理。 |

H@H 是单独确认的远程派单，由绑定客户端接收。图片配额只供查看，不能用来推算归档费用。账户身份、版本或报价变化会要求重新确认。

### 大文件续传

- 计划切换网络时，先点「暂停」，切换完成后点「继续」。临时断网会自动重试，重试耗尽后点「继续下载」。应用重开时会从磁盘恢复进度，手动暂停的任务仍保持暂停。
- 服务器支持字节范围时，EhBinder 优先用强 ETag 续传。没有可靠标识时会回读最多 64 KiB，与本地末尾逐字节比对。下载完成后会校验整个 ZIP 和各条目的 CRC。
- 如果链接被拒绝，可切回原网络点「重试原链接」，或点「核实原申请」只读查询。根据 [EHWiki 的归档说明](https://ehwiki.org/wiki/Archives#Limits)，一条链接有效期一周，最多允许两个 `/24` IP 网段。以站点实际响应为准。
- 如果服务器忽略大文件的范围请求或文件内容变化，应用会停止拼接并保留进度。**「从头下载」会在确认后删除已下载片段**，继续使用现有链接。重试和续传都不会自动重新申请。

## 书库与数据

举例来说，选择 `Mihon/local` 后，GID 1234567 的三页作品会写到以下位置。

```text
1234567-Binder Sample/
└── 1234567.cbz
    ├── 00000001.jpg
    ├── 00000002.webp
    ├── 00000003.png
    ├── ComicInfo.xml
    └── gallery.json
```

Mihon CBZ v1 保留图片原始字节，所有条目均使用 ZIP STORED。包内包含 ComicInfo 2.1 草案字段和版本为 1 的画廊记录、原名与页码映射。完整来源链接可能含画廊 Token，分享成品时请留意。Revived 可直接打开单包，EhBinder 不生成 `.ehviewer`，也不向 Revived 登记下载项。

- 同一书库中同 GID、同版本的成品默认跳过。原图和重采样使用不同目录。无 GID 的本地文件以原文件名建目录，重名时请改名。
- 任务使用应用专属暂存，卸载会清空。需要保留的 ZIP 请先在「设置」的存储管理中导出。移除任务记录与删除暂存原包是两个操作。
- 写入中断、空间不足或校验失败会保留原包。通过成品回读和登记后才清理符合条件的内部原包，含额外附件或存在缺页风险的原包会保留供检查。
- 清理导入副本前会核对外部原件。原件已改变或移走时，可以选择「导出并清理」，验证导出文件后再清理暂存副本。

## 从源码构建

在 Linux x86_64 上准备 JDK 21、Python 3.11+、Android SDK 命令行工具和 rustup。配置 `JAVA_HOME`、`ANDROID_HOME` 和 PATH 后在仓库根目录运行以下命令。

```sh
sdkmanager "platform-tools" "platforms;android-37.2" "build-tools;37.0.0" "build-tools;36.0.0" "ndk;30.0.16248370"
rustup toolchain install 1.94.0 --profile minimal --component rustfmt --target aarch64-linux-android,armv7-linux-androideabi,i686-linux-android,x86_64-linux-android
cargo test --locked --manifest-path native/Cargo.toml
./gradlew :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest -PbuildAbis=x86_64
./gradlew :app:assembleRelease :app:lintRelease
```

本地回环测试默认用 16 MiB 模拟 ZIP。要验证 2 GiB 以上的偏移量，可预留至少 7 GiB 空间后运行以下命令。将 `3072` 改为 `6144` 可测试 ZIP64 和 4 GiB 以上的偏移量，需预留至少 13 GiB 空间。测试会强制断开两次，核对范围请求和最终 SHA-256。

```sh
EHBINDER_STRESS_MIB=3072 ./gradlew :app:testDebugUnitTest --tests '*ResumeTransportTest*' --rerun -PbuildAbis=x86_64
```

Gradle Wrapper 9.8.2、AGP 9.5.0、Kotlin 2.4.21，其他组件见 [版本目录](gradle/libs.versions.toml) 和 [Cargo.lock](native/Cargo.lock)。Rust 使用 NDK 交叉链接。最低 API 26，目标 API 36，编译 SDK 37.2。

APK 在 `app/build/outputs/apk/` 下。调试版包名带 `.debug`，可与正式版共存。示例只为 x86_64 模拟器构建调试包，去掉 `-PbuildAbis` 可构建全部架构。Release 默认未签名，正式签名和安装核验由 [GitHub Actions](.github/workflows/release.yml) 完成。复测真实阅读器请参阅 [离线交叉阅读流程](.github/workflows/readers.yml)。

## 许可与来源

[GPL-3.0-or-later](LICENSE) · [Apache-2.0 条款](LICENSE-APACHE) · [来源、版权与改造记录](NOTICE)

EhBinder 是独立项目，与站点、Mihon 及其维护者没有隶属关系。
