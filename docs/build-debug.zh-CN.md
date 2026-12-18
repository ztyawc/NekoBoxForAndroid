# 在 GitHub Actions 构建调试包

在仓库的 [Build debug APK](https://github.com/ztyawc/NekoBoxForAndroid/actions/workflows/build-debug.yml) 页面选择 **Run workflow**。工作流仅使用 GitHub 托管的 Ubuntu 运行器，不需要本机编译、模拟器或正式签名密钥。

| 想构建的版本 | 分支 | `baseline` | 应用源码 | 目标 API |
| --- | --- | --- | --- | --- |
| 第二阶段开发版 | `feature/stage-2` | 不勾选 | 触发时选中的提交 | 37 |
| Android 17 适配版 | `feature/android-17` | 不勾选 | 触发时选中的提交 | 37 |
| 原版 1.4.2 对照包 | `main` | 勾选 | 固定为 `5768494` | 35 |

三条路径都保留最低 API 21，构建 `:app:assembleOssDebug`。对照包固定的是应用和内核源码，使用本项目调试工作流锁定的构建工具与规则数据。它不会复用原作者的发布签名。

Android 17 适配版使用 JDK 17、Gradle 9.4.1、AGP 9.2.1、Kotlin 2.4.21、KSP 2.3.16 和 NDK 29.0.14206865。保留原版内核源码，升级 Room 至 2.7.2，沿用原有数据库版本和迁移规则。

## 产物与检查

运行成功后，从该次运行的 **Artifacts** 下载 `NekoBox-debug-<提交短码>`，保留期为 14 天。压缩包有四个独立 APK 和一份 `SHA256SUMS`。大多数近年的安卓手机使用 `arm64-v8a`。如需核对文件，可在解压目录执行 `sha256sum --check SHA256SUMS`。

- 工作流检查 APK 签名、调试标识、目标 API、各架构的原生库和两份规则资源。
- Android 17 分支还会检查最低 API、局域网权限声明、64 位 APK 的 ZIP 对齐和原生库的 ELF 加载段对齐。依据见 [Android 的 16 KB 内存页说明](https://developer.android.com/guide/practices/page-sizes)。
- 原版和第一阶段的调试包名均为 `moe.nb4a.debug`，与原版正式包 `moe.nb4a` 分开。运行器使用临时调试签名，不同运行生成的 APK 可能无法相互覆盖。切换前保留数据备份，避免直接清空已有配置。[Android 应用签名](https://developer.android.com/studio/publish/app-signing)

## 第二阶段开发版

选择 `feature/stage-2`，保持 `baseline` 关闭。工作流在 GitHub 托管运行器上运行 JVM 单元测试、SQLite 文件回滚检查与打包。安装包显示为 **NekoBox Dev**，包名 `moe.nb4a.dev`，与原版正式包及第一阶段调试包分开。可以保留上一版，在 Dev 中导入备份。两者不共享应用数据，测试时只开启其中一个代理服务。

- 开发证书 SHA-256 为 `583b7af36b86d6b84eeee967f1e4499cf65c78e795b96e891b0a0d4164645625`。工作流只在 APK 生成后将 `NB4A_DEBUG_KEYSTORE_B64` 仓库密钥交给独立签名步骤，每个 APK 都须通过证书校验。使用标准 Android 调试密码，密钥文件应始终保密。详情见 [apksigner](https://developer.android.com/tools/apksigner)。
- 使用相同包名和证书的后续开发包可覆盖升级。GitHub 无法直接读回已保存的密钥，删除或覆盖它会失去这条升级路径。勿用于正式发布。
- 第二阶段的主库版本为 7，首次升级会新增订阅撤销记录表。保留 1.4.2 的 v1 备份格式，额外记录分组的选择器、前置和落地代理选项。旧备份中缺失的选项不能自动还原。切换前先保留原始备份，文件含敏感配置，勿粘贴到公开讨论区。
- [第二阶段验收清单和内核评估](stage-2.zh-CN.md)列出验收步骤、触发更新保护的条件和当前限制。

## Android 17 真机验收范围

工作流只检查文件，不会安装或启动应用。以下行为需另外在真机上确认。

1. 首次启动与普通公网连接不会主动请求局域网权限，VPN 启停及通知行为正常。
2. 在设置中点按「局域网访问权限」。拒绝授权后，自动生成的本地代理配置应只监听本机。授权后，是否开放共享仍由「允许来自局域网的连接」控制。
3. 从系统设置撤销权限后，返回应用核对提示，重新启动服务验证本机监听。全量自定义 JSON 仍由用户配置控制。
4. 复核分应用代理、IPv6、切网、休眠恢复及 16 KB 内存页设备的原生库加载。Android 17 的局域网权限范围见[官方说明](https://developer.android.com/privacy-and-security/local-network-permission)。
5. 修改节点、分组、路由规则和 JSON 后，分别用返回手势、系统返回键及工具栏关闭按钮退出，应能保存、放弃或取消。未修改时直接退出。参见 [Android 16 起的返回手势行为变化](https://developer.android.com/about/versions/16/behavior-changes-16)。
6. 在空白调试环境导入脱敏的 1.4.2 备份，核对节点、分组、规则顺序、分应用名单和设置。重新导出和导入，核对数据仍一致。导入会覆盖已选数据，请避免在有重要数据的环境操作。
