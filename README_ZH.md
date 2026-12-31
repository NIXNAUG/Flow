<div align="center">

<img src="docs/icon.png" width="96" alt="Flow">

# Flow

链式代理客户端，把代理节点和你自己的静态 IP 串起来

[![Release](https://img.shields.io/github/v/release/NIXNAUG/Flow)](https://github.com/NIXNAUG/Flow/releases/latest)
[![License](https://img.shields.io/badge/license-GPL--3.0-blue)](LICENSE)
![Android](https://img.shields.io/badge/Android-8.0%2B-3DDC84)
![Windows](https://img.shields.io/badge/Windows-10%2B-0078D4)
![macOS](https://img.shields.io/badge/macOS-13%2B-555555)

[English](README.md) | 中文

</div>

> [!IMPORTANT]
> **Flow 是纯客户端工具。** 不提供代理节点、订阅、静态 IP 或任何网络服务，项目也不运营服务器。这些需要你自行获取，并合法使用。见 [可接受使用](AUP.md#中文)。

**[下载](#下载与验证)** · [快速开始](#快速开始) · [流量走向与边界](#流量走向与边界) · [隐私](#隐私与网络行为) · [故障排查](#故障排查) · [构建](#构建与贡献)

## 它是什么，不是什么

```text
你的设备 → 代理节点 → 你的静态 IP → 网站
```

不管用哪个代理节点，网站看到的都是你的静态 IP。

适合这些情况：

- 需要固定的出口 IP，不随节点变化
- 链路断开时，宁可暂时上不了网，也不要从别的 IP 出去
- 手机和电脑要用同一个出口

使用前需要准备：

- 订阅，或者自己的代理节点
- 一个支持 SOCKS5 或 HTTP 代理的静态 IP。这一项可以不填，此时出口是代理节点的 IP

Flow 不是：

- VPN 服务商或代售方。没有内置节点和订阅，也不推荐任何服务商
- 匿名工具。静态 IP 的服务商、你登录的网站，仍然可以识别你
- 接入公司内网的工具，也不保证任何网站或服务一定能访问

![Mac 版，示例数据](docs/zh/mac.png)

<details>
<summary><b>更多截图：Windows、Android（示例数据）</b></summary>

![Windows 版](docs/zh/windows.png)

| 仪表盘 | 选择出口 | 配置 | 设置 |
|---|---|---|---|
| ![仪表盘](docs/zh/home.png) | ![选择出口](docs/zh/nodes.png) | ![配置](docs/zh/config.png) | ![设置](docs/zh/settings.png) |

</details>

## 下载与验证

只有 [GitHub Releases](https://github.com/NIXNAUG/Flow/releases/latest) 是官方渠道。网盘、群文件等其他来源都不是官方文件。

| 系统 | 文件 | 要求 | 架构 |
|---|---|---|---|
| Android | `Flow-版本号.apk` | Android 8.0 及以上 | 64 位 ARM |
| Windows | `Flow-Setup-版本号.exe` | Windows 10 及以上，需要管理员权限 | x64 |
| macOS | `Flow-版本号.dmg` | macOS 13 及以上 | 仅 Apple 芯片 |

实际测试过的系统：Android 16 和 17，macOS 27.4 测试版。其他满足要求的版本没有逐一测试。

### 1. 核对文件

算出文件的 SHA-256，和发布页上这个文件旁边显示的，或 `SHA256SUMS` 里的对比：

```powershell
# Windows PowerShell
Get-FileHash .\Flow-Setup-版本号.exe
```

```bash
# macOS 或 Linux
shasum -a 256 Flow-版本号.dmg
```

不一致就删掉重新下载。一致说明它就是这里发布的那个文件，但这不能代替代码签名。

安卓安装包有签名。从 26.4.1 起使用下面这个证书，可以用 `apksigner verify --print-certs` 核对：

```text
SHA-256: 5a8fd338122de2bec04cbaf8a814915693cb7901028f1de06841b4c668324430
```

26.1 到 26.4 用的是以前的密钥（`14bdaf8a…36a4a1`），已经停用。从这些版本换到 26.4.1 或更新的版本时，先记下订阅链接和静态 IP，卸载旧版，再安装新版。

Windows 和 Mac 的安装包**没有**付费的代码签名，Mac 版也没有经过苹果公证，所以第一次打开时系统会提醒。请先确认 SHA-256 一致，再继续。也可以 [自己构建](docs/zh/building.md)，并 [核对结果](docs/zh/building.md#可复现构建)。

### 2. 安装

- **Android**：打开 apk。系统提示时，允许浏览器或文件管理器安装应用。
- **Windows**：运行安装程序。出现「Windows 已保护你的电脑」，并且 SHA-256 一致时，点「更多信息」，再点「仍要运行」。每次打开 Flow，系统都会请求管理员权限，建立虚拟网卡需要它。
- **macOS**：打开 dmg，把 Flow 拖进「应用程序」，再从那里打开。被系统拦住，并且 SHA-256 一致时，到「系统设置 → 隐私与安全性」点「仍要打开」。然后输入开机密码，安装建立虚拟网卡用的后台程序。更新后要再输一次，重启后不用。

## 快速开始

Flow 刚装好时是空的，不含任何节点。

1. 退出其他 VPN 和代理软件。
2. 打开「配置」，在「代理」里添加自己的订阅或节点。
3. 在「静态 IP」里填写出口，没有就留空。
4. 回到「仪表盘」，点启动按钮。安卓第一次启动时要允许建立 VPN 连接。
5. 核对仪表盘上的出口 IP，确认是你的静态 IP。

所有线路都不通时不会连接，并提示问题出在代理节点还是静态 IP。

静态 IP 可以手动填写、扫码，或按下面任意一种格式粘贴：

```text
203.0.113.10:1080:用户名:密码
用户名:密码@203.0.113.10:1080
socks5://用户名:密码@203.0.113.10:1080
https://用户名:密码@203.0.113.10:443
```

`ss://`、`vmess://`、`vless://`、`trojan://` 等节点链接也可以作为出口。

<details>
<summary><b>支持的协议</b></summary>

Shadowsocks、ShadowsocksR、VMess、VLESS、Trojan、Hysteria、Hysteria2、TUIC、AnyTLS、SOCKS5、HTTP / HTTPS、Snell、WireGuard、Mieru、SSH。

</details>

## 流量走向与边界

填写了静态 IP，并且虚拟网卡打开时：

| 流量 | 处理方式 |
|---|---|
| 局域网地址、`.local`、`.lan` | 直连 |
| 其他流量 | 代理节点 → 静态 IP |
| DNS 查询 | 经链路走 DoH（`1.1.1.1`、`8.8.8.8`） |
| QUIC（UDP 443） | 拒绝，浏览器会改用 TCP |
| 其他 UDP | 走链路；静态 IP 不支持 UDP 时拒绝 |
| IPv6 | 由虚拟网卡接管，不会绕过链路 |
| 绕过虚拟网卡的连接 | 断开，重连后走链路 |
| 链路断开期间的流量 | 拦住，恢复后自动放行 |

### 断线保护（fail closed）的边界

链路断开时，Flow 拦住流量，不改用节点的 IP，也不直连。

它只保护 Flow 运行期间进入 Flow 的流量，**不包括**：

- **Flow 停止、退出或意外关闭后。** 设备恢复直接联网。Mac 版的后台程序在虚拟网卡打开时意外关闭的话，流量会一直拦着，直到它自动重启并重新连接。安卓可以在系统的 VPN 设置里为 Flow 打开「始终开启的 VPN」和「屏蔽未使用 VPN 的所有连接」，此后 Flow 停止时手机无法上网。
- **关闭虚拟网卡后。** 没有使用代理的应用会直接联网。
- **局域网流量。** 始终直连。

提示会比拦截晚一些。有应用在联网时，一般约 20 秒内显示「链路中断」。没有应用联网时，要等下一次重测，可能要几分钟；Mac 版约每 30 秒检查一次。

新的订阅或设置有问题时，Flow 继续使用原来的，并给出提示。

### 虚拟网卡

默认**打开**。在仪表盘关闭后：

| 系统 | 走链路的应用 | 其他应用 |
|---|---|---|
| Android | 代理设为 `127.0.0.1:7890`（HTTP 或 SOCKS5）的应用 | 使用手机自己的网络 |
| Windows、macOS | 遵循系统代理的程序，例如多数浏览器 | 直接联网 |

停止或退出时，还原原来的系统代理设置。Flow 的端口只监听 `127.0.0.1`，没有密码，同一台设备上的其他程序也能使用。

### 自动选线

- 每个代理节点都连同静态 IP 一起测速。连接时使用测到的最快线路。
- 连接期间约每 5 分钟重测一遍所有线路，安卓版只在亮屏时测。
- 别的线路快 50 毫秒以上，或者当前线路断了，才会切换。慢但还通的线路不算断开。
- 想一直用某个节点，可以在「代理」页固定它。它断开时，Flow 拦住流量，不会自动换别的。

### 热点共享（仅安卓）

连接手机热点的设备也能走这条链路，不需要 root。默认**关闭**。打开后，连上热点的人都会使用你的静态 IP，请设置强度足够的热点密码。自动模式还需要打开无线调试。见 [热点共享](docs/zh/hotspot.md)。

## 隐私与网络行为

**没有遥测，也没有自己的服务器。** Flow 会连接以下第三方，全部列在这里：

| 用途 | 地址 | 走不走链路 | 对方能看到什么 |
|---|---|---|---|
| 添加或刷新订阅 | 你填写的链接 | 先直连，失败后再走链路。Windows 版和 Mac 版在连接并打开虚拟网卡时走链路 | 直连时是你的**真实 IP**，以及订阅链接 |
| 测速 | `www.gstatic.com` | 走。线路全部不通时，还会绕过静态 IP 单独测节点 | 静态 IP，或节点的 IP |
| DNS | `1.1.1.1`、`8.8.8.8` | 走 | 静态 IP，以及查询的域名 |
| 解析代理节点的域名 | `223.5.5.5`、`1.1.1.1` | **不走** | 你的**真实 IP**，以及节点的域名 |
| 解析局域网域名 | 系统 DNS、`223.5.5.5` | **不走** | 你的**真实 IP**，以及查询的域名 |
| 查询出口 IP | `api.ip.sb`、`ipwho.is`、`ipapi.co`、`ipinfo.io`、`api.ipify.org`，依次尝试，有一个成功为止 | 走 | 静态 IP |
| 检查更新，可以关闭 | GitHub | 连接时先走，失败或未连接时直连 | 静态 IP；直连时是你的**真实 IP** |

没有填静态 IP 时，表中的「静态 IP」换成代理节点的 IP。代理节点的服务商始终能看到你的真实 IP。

订阅、节点和账号密码只保存在本机。日志和访问过的域名缓存也在本机，其中 Windows 版和 Mac 版的日志会记录连接失败的域名。存放位置和清除方法见 [隐私说明](PRIVACY.md#中文)。

## 平台注意事项

**Android**

- 部分系统会冻结后台应用。请允许 Flow 在后台运行，并打开自启动权限。
- 关机时 Flow 正在运行的话，开机后会自动重新连接。

**Windows**

- 关闭窗口后，Flow 留在任务栏右侧的托盘区继续运行。右键点图标可以停止或退出。不需要时，可以在「设置」里关闭。
- 端口 `7890` 被占用时会换用其他端口。关闭虚拟网卡后，仪表盘会显示实际端口。
- 连接并打开虚拟网卡时，Flow 用系统自带的筛选平台（WFP）拦住绕过虚拟网卡的连接。之前建立的连接会断开，重连后走链路。坚持使用真实网卡的软件，例如其他 VPN、部分远程桌面和虚拟机软件，在 Flow 停止前可能无法联网。Flow 停止或关闭后，系统会删除这些规则，「Windows 防火墙」的设置不变。

**macOS**

- 关闭窗口后，Flow 留在菜单栏继续运行。点图标可以打开、停止或退出。
- 代理在后台程序里运行，窗口意外关闭时不受影响。
- 连接并打开虚拟网卡时，Flow 用系统自带的防火墙（`pf`）拦住绕过虚拟网卡的连接。之前建立的连接会断开，重连后走链路。坚持使用真实网卡的软件，例如其他 VPN、部分远程桌面和虚拟机软件，在 Flow 停止前可能无法联网。停止时会删除这些规则，不修改 `/etc/pf.conf`。
- 卸载时先在「设置」里点「卸载后台程序」，再把 Flow 移到废纸篓。订阅和静态 IP 会留在 `/Library/Application Support/Flow`，直到你删除这个文件夹。

## 故障排查

> [!CAUTION]
> 分享截图或日志前，先去掉订阅链接、静态 IP 地址、用户名和密码。

<details>
<summary><b>一直提示「链路中断」</b></summary>

**原因**：网络、代理节点或静态 IP 不稳定。提示里会写明是哪一个。

**处理**：固定了节点的，换一个或改回自动。连不上静态 IP 的，检查有没有过期，并向服务商确认连接数限制。节点都不通的，先停止 Flow，确认网络正常，再刷新订阅。

</details>

<details>
<summary><b>提示「机场节点是通的，但都连不上静态 IP」</b></summary>

**原因**：静态 IP 填写有误、已经过期，或者服务商限制来源地区。（提示里的「机场节点」就是代理节点。）

**处理**：检查类型、地址、端口、用户名和密码，再换一个地区的节点试试。

</details>

<details>
<summary><b>没有使用延时最低的线路</b></summary>

**原因**：固定了某个节点；或者相差不到 50 毫秒，此时 Flow 会继续用当前线路。

**处理**：固定了节点的，在「代理」页点「自动用延时最低的组合」。

</details>

<details>
<summary><b>打不开公司或学校的内部网站</b></summary>

**原因**：内部网址通常只有内部的 DNS 认得，而 Flow 的 DNS 查询走链路。

**处理**：用内网 IP（如 `10.x`、`192.168.x`）可以直接打开。只能用网址访问时，先停止 Flow。Flow 不能代替公司的 VPN。

</details>

<details>
<summary><b>酒店、机场的 Wi-Fi 不能用</b></summary>

**原因**：这类网络要先在网页上登录。

**处理**：停止 Flow，登录好以后再启动。

</details>

<details>
<summary><b>订阅里的节点少了几个</b></summary>

**原因**：名称里含有「流量」「到期」「官网」「Traffic」「Reset」等字样的，会被当作提示信息，不当作节点。名称是 `DIRECT`、`REJECT`、`GLOBAL` 等代理核心保留名字的也不显示。

**处理**：如果其中有真正的节点，换个名字手动添加。

</details>

<details>
<summary><b>Android：切到后台后断开，或热点不能用</b></summary>

后台断开见 [平台注意事项](#平台注意事项)，热点见 [热点共享](docs/zh/hotspot.md#常见问题)。

</details>

<details>
<summary><b>Windows：提示另一个代理软件的虚拟网卡开着，或虚拟网卡没有打开</b></summary>

**原因**：两个虚拟网卡会互相抢流量，或者安全软件拦截了网卡驱动。

**处理**：退出另一个代理软件，或关闭它的 TUN 模式，再启动 Flow。还是不行时，查看日志 `%LOCALAPPDATA%\Flow\flow.log`。

</details>

## 构建与贡献

- [构建和项目结构](docs/zh/building.md)：准备工作、命令、测试和可复现构建
- [参与贡献](CONTRIBUTING.md#中文)：反馈问题和提交 Pull Request
- [安全](SECURITY.md#中文)：漏洞请私下报告，不要发公开 Issue

## 许可证与致谢

Flow 以 [GPL-3.0](LICENSE) 许可发布。每个版本对应的源码，就是本仓库里同名的标签。

| 组件 | 版本 | 许可证 | 用途 |
|---|---|---|---|
| [mihomo（FlClash 分支）](https://github.com/chen08209/Clash.Meta/tree/fea29264f541cba170bb8b7dda84697aa1dbcc3b) | 提交 `fea29264f541` | GPL-3.0 | 代理核心，Windows 版和 Mac 版从源码编译 |
| [FlClash](https://github.com/chen08209/FlClash/tree/v0.9.5) | 0.9.5 | GPL-3.0 | 安卓版使用它编译好的核心 `libclash.so` 和 Java 接口，未修改。FlClash 0.9.5 使用的就是上面那个 mihomo 提交 |
| [Wintun](https://www.wintun.net/) | 随 sing-tun 0.4.29 附带 | [预编译文件许可](third/wintun/LICENSE) | Windows 版的虚拟网卡驱动 |
| [jsQR](https://github.com/cozmo/jsQR) | 1.4.0 | [Apache-2.0](third/jsqr/LICENSE) | 二维码识别，未修改 |
| [country-flag-icons](https://gitlab.com/catamphetamine/country-flag-icons) | 1.6.22 | [MIT](third/country-flag-icons/LICENSE) | 国旗图标 |
| [go-webview2](https://github.com/jchv/go-webview2) | 见 [go.mod](go.mod) | MIT | Windows 版的窗口 |

[THIRD_PARTY.txt](assets/THIRD_PARTY.txt) 列出全部组件的版本和许可全文，在 App 的「设置」→「第三方许可」里也能看到。

另外参考了：[prism_ui](https://github.com/chen08209/prism_ui)（GPL-3.0）的底栏动画参数；[Shizzi](https://github.com/carlelieser/shizzi)（MIT）和 [v2rayNG #5903](https://github.com/2dust/v2rayNG/pull/5903)（GPL-3.0）的热点思路；AOSP adb 和 BoringSSL SPAKE2 的无线调试协议。

Flow 是独立项目，与这里提到的项目和公司没有关联，也没有得到它们的认可。相关名称和商标归各自所有者所有。

## 合规

请遵守所在地的法律法规，以及所用服务的条款。禁止违法使用和滥用，见 [可接受使用](AUP.md#中文)。

中英文内容不一致时，以英文版为准。
