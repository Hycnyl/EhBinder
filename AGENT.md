# EhBinder 开发约定

EhBinder 是独立的 Android 下载与归档应用。以 Kotlin、Material 3 Expressive 和 Rust 解析器实现，包名固定为 `com.hycnyl.ehbinder`。保留应用的独立会话、数据目录和正式证书。禁止修改阅读器数据库或为不存在的站点信息编造页码、Token、pToken 或身份文件。

## 工作习惯

- 先读本文件和 README，核对分支与工作区，保留维护者已有改动。长任务在本文件末尾暂记阶段、验证及下一步，全部完成后移除进度段。结果保存在 Actions、测试制品和发布说明，及时清理本轮临时材料。
- 依赖锁定明确版本，功能库优先稳定版。工具链及界面调整不得顺带改变用户资料格式。保留上游许可、原始版权和 NOTICE 中的来源。README 保留安装方式、截图、素材和致谢。界面中英文同步，动态配色默认开启，适配深色及大字体，纯图标必须有无障碍描述和提示。
- 网络验证仅用脱敏响应、模拟服务和本地测试数据。保留正式 HTTP 客户端的回环测试以防重定向、断线或服务器要求重试时重复提交。预览不能申请。涉及费用的操作必须由用户明确确认，不自动重放；重试元数据、下载、归档和清理应各自独立。
- 所有文件交接先持久化阶段，后调度。外部原件永不删除。正式成品须回读验证内容完整性、页序、CRC、哈希和元数据并登记后，才可清理自有原包。授权失效、空间不足、结果不确定时保留源文件。
- 新版本保持可覆盖安装。新增或升级 Room schema 必须保留历史 schema、迁移与迁移测试，严禁破坏性重建。已发布格式须保持可读。
- 验证优先使用 GitHub Actions。按改动运行相关 Rust、JVM、模拟器、安装和升级验证，区分静态审查、构建、模拟环境与真实设备结果。正常发布检查 API 26、33、36，首次发布没有上版时验证同签名重装。真实消费、真实账户和用户书库不得用于自动化测试。
- 影响用户的变更完成后，除非维护者另有指示，递增版本名与版本码，更新简明中文说明并按正式流程发布。通过 GitHub Actions 从指定提交构建、独立签名、核验并发布 universal、arm64-v8a、armeabi-v7a、x86_64、x86，附 SHA256SUMS.txt 和 release-info.json。发布后校验公开下载。
- 仅在受信任的主分支签名作业中使用 EHBINDER_KEYSTORE_B64 和 EHBINDER_STORE_PASSWORD，分别解码为 PKCS#12 和完整 credentials.json。签名目录 0700，文件 0600，签名结束清除。密钥、Cookie、密码、直链和未脱敏样本不得进入源码、日志、制品或发布包。凭据缺失时恢复维护者备份，不生成替代证书。
- 正式证书 SHA-256 固定为 `df04c11cb174afed5d58d949b36c06d7f543b39757c4f66d2d583af12a656827`。保留原生库 16 KiB 对齐、V2/V3 签名、签名后逐包复核。

## 构建与测试

- 工具链版本见 [README](README.md) 和版本目录。兼容基准为 minSdk 26、targetSdk 36，正式应用包名固定。调试版使用 `.debug` 后缀。原生库通过 [build-native.py](tools/build-native.py) 从锁定的 Rust 依赖构建，JNI 包路径、R8 规则及原生符号必须一起核实。
- [Android checks](.github/workflows/build.yml) 在主分支代码变更、PR 和手动触发时执行。Rust 解析、JVM、调试包和设备测试应使用相同源码。Android 13 的全新模拟器使用系统选择器授权专用空目录。先验收登录前的分享，再用独立测试 APK 注入模拟 HTTP 响应，验证 Android CookieManager 的会话隔离、Room、Keystore、前台队列和 SAF，最后在普通应用中离线导入。只对全新测试模拟器运行 tools 下的 adb 脚本。
- [交叉阅读](.github/workflows/readers.yml) 在修改归档、元数据或读者兼容性时运行。传入成功的 Android checks 的运行 ID，使用生成的三页 CBZ、固定摘要的两款阅读器、独立离线模拟器。检查一部作品、一个章节、标题、画师、标签、封面、三种图片格式和阅读顺序。保留动作日志和截图于对应运行。
- 首版 Room 基线保存在 `app/schemas/`。数据库工作完成后比对历史 schema，并明确告知维护者有无结构改变。既有安装升级不得丢弃用户数据。涉及破坏兼容性的调整需先交由维护者评估。
- 各类验证报告放在 Actions 日志、Artifact 和 Release 说明中。README 保持面向用户的使用说明和可复现命令，不新增临时交付文档。

## 发布入口

在受信任的 `main` 顶端运行。发布前在 `app/build.gradle.kts` 确认版本，在 `releases/v<版本名>.md` 写好说明。预演默认关闭公开发布开关，签名作业只读取同一次运行构建的五个 APK。下面的 `RUN_ID` 指向 Android checks 的成功运行。

```sh
gh workflow run verify-signing.yml --ref main
gh workflow run build.yml --ref main
gh workflow run readers.yml --ref main -f sample_run="$RUN_ID"
gh workflow run release.yml --ref main -f publish=false
```

检查目标提交的 Android checks 成功后，从该提交运行正式发布。

```sh
gh workflow run release.yml --ref main -f publish=true
```

[发布流程](.github/workflows/release.yml) 检查 Gradle/Kotlin 元数据、Profile、包名、版本、SDK、架构、ZIP CRC、16 KiB 对齐和签名。API 26、33、36 的安装作业验收同一套签名文件，API 36 使用 16 KiB 页。升级基线使用上个正式版的通用包。首版验证通用包重装与覆盖安装 x86_64 包。

发布作业核对主分支与来源提交、构建运行、设备检查、草稿文件和公开资产，禁止覆盖已发布文件。保持 main 稳定至校验结束。仅发布步骤失败时，核实草稿、标签和源提交后可在原运行重试失败作业。已公开时先核对资产，勿改写标签。将七个公开文件放在空目录，在标签对应源码中可用下列命令复核。

```sh
python3 tools/release.py verify --input ./delivery
```
