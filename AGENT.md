# EhBinder 开发约定

EhBinder 是独立的 Android 下载与归档应用。以 Kotlin、Material 3 Expressive 和 Rust 解析器实现，包名固定为 `com.hycnyl.ehbinder`。保留应用的独立会话、数据目录和正式证书。禁止修改阅读器数据库或为不存在的站点信息编造页码、Token、pToken 或身份文件。

## 工作习惯

- 先读本文件和 README，核对分支与工作区，保留维护者已有改动。长任务在本文件末尾暂记阶段、验证及下一步，全部完成后移除进度段。结果保存在 Actions、测试制品和发布说明，及时清理本轮临时材料。
- 依赖锁定明确版本，功能库优先稳定版。工具链及界面调整不得顺带改变用户资料格式。保留上游许可、原始版权和 NOTICE 中的来源。界面中英文同步，动态配色默认开启，适配深色及大字体，纯图标必须有无障碍描述和提示。
- 网络验证仅用脱敏响应、模拟服务和本地测试数据。预览不能申请。涉及费用的操作必须由用户明确确认，不自动重放；重试元数据、下载、归档和清理应各自独立。
- 所有文件交接先持久化阶段，后调度。外部原件永不删除。正式成品须回读验证内容完整性、页序、CRC、哈希和元数据并登记后，才可清理自有原包。授权失效、空间不足、结果不确定时保留源文件。
- 新版本保持可覆盖安装。新增或升级 Room schema 必须保留历史 schema、迁移与迁移测试，严禁破坏性重建。已发布格式须保持可读。
- 验证优先使用 GitHub Actions。按改动运行相关 Rust、JVM、模拟器、安装和升级验证，区分静态审查、构建、模拟环境与真实设备结果。正常发布检查 API 26、33、36，首次发布没有上版时验证同签名重装。真实消费、真实账户和用户书库不得用于自动化测试。
- 正式发布前递增版本名与版本码，更新简明中文说明。通过 GitHub Actions 从指定提交构建、独立签名、核验并发布 universal、arm64-v8a、armeabi-v7a、x86_64、x86，附 SHA256SUMS.txt 和 release-info.json。发布后校验公开下载。
- 仅在受信任的主分支签名作业中使用 EHBINDER_KEYSTORE_B64 和 EHBINDER_STORE_PASSWORD，分别解码为 PKCS#12 和完整 credentials.json。签名目录 0700，文件 0600，签名结束清除。密钥、Cookie、密码、直链和未脱敏样本不得进入源码、日志、制品或发布包。凭据缺失时恢复维护者备份，不生成替代证书。
- 正式证书 SHA-256 固定为 `df04c11cb174afed5d58d949b36c06d7f543b39757c4f66d2d583af12a656827`。保留原生库 16 KiB 对齐、V2/V3 签名、签名后逐包复核。

## 临时进度

- 仓库初始化完成，[独立凭据检查](https://github.com/Hycnyl/EhBinder/actions/runs/52105078790)通过。环境已配置，已核对 Revived d47ea5ba 及 Mihon v0.21.3。下一步完成报价预览与会话。

- 阶段 1 已接通原生解析、账户与分享预览。两项 Rust 和四项 JVM 测试通过。开始 Android 13 离线安装和分享自检。
- [第一阶段提交](https://github.com/Hycnyl/EhBinder/commit/05b7a0b)的 [Android 13 模拟器安装和在运行应用分享](https://github.com/Hycnyl/EhBinder/actions/runs/52106804126)通过。Room v1 与单流下载已接通，申请和传输的 14 项 JVM 回归通过。下一步验证离线处理和成品发布恢复。
- [仅下载模拟器验证](https://github.com/Hycnyl/EhBinder/actions/runs/52108002612)通过。离线整理、校对、目标存储恢复与元数据已接通，28 项 JVM 测试通过。三页样本通过 ComicInfo 2.1 草案 XSD 与独立 ZIP 读取验证。下一步进行队列联动与阅读器回归。
- 三页样本在 [Mihon 0.21.3 和 Revived 1.17.45](https://github.com/Hycnyl/EhBinder/actions/runs/52110420354) 的正式 APK 完成实读回归。设置、图标、独立签名与候选包检查已接入。下一步复测小屏和持久任务联动，再核实正式安装。
- [三项设备联动](https://github.com/Hycnyl/EhBinder/actions/runs/52111531393)通过，包含 SAF、数据库重开与历史包。首次候选签名成功，Android 13 与 16 安装通过，8.0 的模拟器启动时断网命令退出，已增加状态检查。补充 UI 全链路、独立清理唤醒和元数据合并回归，本地 31 项 JVM 测试通过。
- [分享确认、重建与重复分享测试](https://github.com/Hycnyl/EhBinder/actions/runs/52112716334)通过，后续文件选择脚本误点路径栏。已修正选择器，补测原地修复 ZIP、冲突页码和正式包离线导入。本地 32 项 JVM 测试通过。
- [系统选择器、前台离线导入与五项设备测试](https://github.com/Hycnyl/EhBinder/actions/runs/52113522960)通过。新增收费前书库去重、暂缓资料/仅下载、校对界面与 35 项 JVM 测试。签名预演已验证五种 ABI 组合，正在排查 API 26 断网和 API 33 DocumentsUI 测试环境。
