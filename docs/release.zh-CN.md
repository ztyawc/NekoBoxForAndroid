# NekoBox for Android 1.5.0 构建说明

此版本由 ztyawc 于 2026-12-19 在 NekoBox for Android 基础上修改，独立维护和签名。改动涉及 Android 17、用户界面、备份与订阅、内核版本、旧配置迁移和新增客户端协议。Android 工程沿用原项目 GPLv3 或后续版本许可，新引入的协议代码按 GPLv3 提供。请保留各组件原有的许可与版权声明。GPLv3 全文位于 Android 工程的 `app/src/main/assets/COPYING` 和发布源码包根目录的 `COPYING`。

## 对应源码

- 发布页的 `NekoBox-1.5.0-source.tar.gz` 中，`android/` 是应用工程。`android/libcore/internal/custom/` 包含 QyProxy、CMCC、UU SNI 和 VK S6 客户端与合成测试数据。代码由 ztyawc 的 Mihomo 和 sing-box 适配实现移植而来。构建不依赖个人仓库或节点账号。
- `sing-box/`、`libneko/` 和 `gomobile/` 放在 `android/` 的同级目录。`COMMITS` 记录各仓库的提交。内核已应用 `android/buildScript/lib/core/sniff.patch`，`android/libcore/go.mod` 和 `go.sum` 使用本次构建解析的版本。
- GitHub 自动生成的标签压缩包只含 Android 仓库。使用标签源码时，由工作流签出 gomobile，`buildScript/lib/core/get_source.sh` 准备其余两个仓库并应用补丁。使用附带依赖的源码包时，直接使用同级源码目录，跳过 Git 检出和补丁步骤。
- Go 模块、Gradle 依赖及规则数据仍通过网络获取。工作流固定了 GeoIP 与 GeoSite 的下载版本并核对 SHA-256。

## 在 GitHub Actions 构建

工程的 `.github/workflows/release.yml` 记录了完整命令。编译、JVM 测试和产物校验均在 GitHub 托管的 Ubuntu 24.04 上进行，不需要模拟器。使用 JDK 17、Go 1.26.12、Android SDK 37.0、Build Tools 37.0.0 和 NDK 29.0.14206865。

1. 在工作目录并排准备上述四个目录。将 Android SDK 路径写入 `android/local.properties`，设置 `ANDROID_NDK_HOME` 指向指定 NDK。按照工作流的规则数据步骤下载、校验和压缩两份数据库。
2. 在 `android/libcore/` 执行工作流列出的模块校验与 Go 测试。使用同级 gomobile 源码构建 `gomobile-matsuri` 和 `gobind-matsuri`，在 `android/` 运行 `buildScript/lib/core/build.sh` 生成 AAR。
3. 在 `android/` 使用 Gradle Wrapper 执行 `-Pnb4a.devApk=true :app:testOssDebugUnitTest` 与 `:app:assembleOssRelease`，再执行 `python3 .github/scripts/check-database.py`。测试用例使用 Debug 变体，分发包使用独立的 Release 变体。未签名 APK 位于 `app/build/outputs/apk/oss/release/`。独立构建者可以使用自己的密钥进行签名，分发独立版本时建议同时修改包名和更新地址。
4. 本仓库的维护者从 `release/1.5.0` 手动触发 **Release Build**，标签填 `v1.5.0`。每次正式发布均需使用新的版本号、版本代码和标签，更新发布说明并在 `nb4a-release` 环境允许对应分支。构建任务核对分支名、版本号和标签。签名任务独立运行，使用该环境的 `NB4A_RELEASE_KEYSTORE_B64` 和 `NB4A_RELEASE_STORE_PASS`。发布任务只接收验证通过的产物，已有标签会阻止发布。

维护者的签名私钥、密码和真实节点配置不属于源码包。正式包名为 `moe.nb4a.ztyawc`。请通过发布页提供的 SHA-256 清单和证书指纹校验下载的二进制文件。
