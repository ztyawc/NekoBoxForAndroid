这是 ztyawc 维护的 NekoBox for Android 社区版本，与上游项目独立发布。

**大多数安卓手机请下载 [arm64-v8a APK](https://github.com/ztyawc/NekoBoxForAndroid/releases/download/v1.5.0/NekoBox-1.5.0-arm64-v8a.apk)**。32 位 ARM 设备使用 armeabi-v7a。Intel 设备按系统架构选择 x86 或 x86_64。

### 这个版本的变化

- 适配 Android 17，目标 API 37，最低 API 21。检查 64 位原生库的 16 KB 内存页对齐。
- 更新内核至 sing-box 1.14.10，适配旧配置、DNS、分流规则和网络切换。
- 新增 QyProxy 主线、CN2、CN2 下载、CMCC 0x80 / 0x82、UU SNI 和 VK S6。支持编辑、订阅导入、分享、备份恢复与测速。详见[节点说明](https://github.com/ztyawc/NekoBoxForAndroid/blob/v1.5.0/docs/custom-nodes.zh-CN.md)。
- 增加连接概览、跨分组节点筛选、订阅变更预览与撤销。改进备份恢复和网络诊断。

### 首次安装与迁移

正式包为 `moe.nb4a.ztyawc`，版本号 1.5.0（235）。可以和原版、NekoBox Dev 共存，应用数据相互独立。请在旧版导出备份，停止旧版服务，再在新版导入并检查分组和规则。确认可用前请保留旧版和备份。备份及节点链接可能包含密码，请妥善保管。

本次自动检查覆盖 Go、JVM、数据库迁移、APK 签名和资源完整性。正式包尚未完成真机和真实节点验证。升级前建议先在常用网络上试用，遇到问题请仅提供脱敏信息。

### 源码与校验

[对应源码包](https://github.com/ztyawc/NekoBoxForAndroid/releases/download/v1.5.0/NekoBox-1.5.0-source.tar.gz) 包含 Android 工程、集成的协议、已应用补丁的内核、libneko、gomobile 和构建说明。[SHA256SUMS](https://github.com/ztyawc/NekoBoxForAndroid/releases/download/v1.5.0/SHA256SUMS) 列出四个 APK 与源码包的摘要。

签名证书 SHA-256 为 `86c88628693e3f9d3f80e17eebb9e21d11a92e8784b97297b63c849ad50f3463`。
