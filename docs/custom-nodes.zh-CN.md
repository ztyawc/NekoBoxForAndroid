# 自定义节点

## 配置和使用

在节点列表打开添加菜单，进入手动添加，选择对应协议。密码、SN 和混淆密钥在编辑器中遮盖。只填写自己有权使用的节点参数。没有自动获取或续期账号凭据的功能。

| 节点 | Mihomo YAML 类型和字段 | 限制 |
| --- | --- | --- |
| QyProxy / CN2 | `type: qyproxy`，填写 `username`、`password`、`sn`、`game-id`、`server-id`。可选 `role`、`client-type`、`game-area`、`zone`、`product`、`version`、`udp` | `role` 默认 `primary`，也支持 `cn2` 和 `cn2_download`。控制地址可用域名或 IPv4。目标限 IPv4，支持 TCP 和 UDP，不支持 UDP 分片 |
| CMCC 教育加速 | `type: socks5`，填写 `username`、`password`、`cmcc-auth-method`，可选 `udp` | 方法为 `"0x80"` 或 `"0x82"`。省略方法时走普通 SOCKS5。扩展不支持 UDP over TCP |
| UU SNI 下载 | `type: uusni`，显式填写 `obfs-key` 和 `sni-crypt` | 服务器为数字 IPv4 地址，TCP，自定义 SNI，无外层 TLS。密钥范围 0–255，布尔值可用 true、false、1、0 |
| VK S6 下载 | `type: vk-s6`，填写 `username`、`password`，可选 `port-end` | 服务器为数字 IPv4 地址，仅 TCP。省略结束端口时使用固定端口，否则在含首尾的区间内随机选端口 |

- YAML 使用 `proxies` 数组。每项包含 `name`、`type`、`server`、`port`。有前导零、纯数字或类似布尔值的文本字段请加引号，避免 YAML 自动转换。
- 支持单个 sing-box 出站 JSON、出站数组及 `outbounds`。出站以 `tag` 命名，端口写作 `server_port`，字段名中连接号改为下划线。CMCC 使用 `type: socks`、`version: "5"` 和 `cmcc_auth_method`。QyProxy 和 CMCC 的 `network: tcp` 关闭用户 UDP，省略时两者均启用。UU 和 VK 仅支持 TCP。
- 四类节点均可用 NekoBox 通用链接 `sn://config?` 分享完整配置。UU 另支持 `uusni://` 标准链接及 Base64 编码的链接列表。标准链接只携带协议基本参数。要保留额外覆写应使用通用链接或备份。
- TCP 测速仅检查服务器端口。VK 的 TCP 测速使用起始端口。通过节点执行的 URL 测试才会经过协议连接。只支持 TCP 的节点请搭配使用 TCP 的远程 DNS，例如 DoH。
- 分享链接、二维码、配置文件及备份可以包含完整凭据。只在可信设备之间传递，勿粘贴到公开工单、聊天截图或构建日志。
