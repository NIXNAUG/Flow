<div align="center">

<img src="docs/icon.png" width="96" alt="Flow">

# Flow

链式代理客户端，用自己的静态 IP 作出口。支持 Android、Windows 和 macOS

[![Release](https://img.shields.io/github/v/release/NIXNAUG/Flow)](https://github.com/NIXNAUG/Flow/releases/latest)
[![License](https://img.shields.io/badge/license-GPL--3.0-blue)](LICENSE)
![Android](https://img.shields.io/badge/Android-8.0%2B-3DDC84)
![Windows](https://img.shields.io/badge/Windows-10%2B-0078D4)
![macOS](https://img.shields.io/badge/macOS-13%2B-555555)

[English](README.md) | 中文

</div>

Flow 把机场节点和你自己的静态 IP 串成一条链。不管换哪个节点，网站看到的都是同一个 IP：

```text
你的设备 → 机场节点 → 你的静态 IP → 网站
```

适合这些情况：

- 需要固定的出口 IP，不想让它随着节点变来变去
- 线路断开时，宁可暂时上不了网，也不要改用别的 IP 直接连出去
- 手机和电脑都要用同一个出口

Flow 只是客户端，**不提供节点和静态 IP**。使用前需要准备：

- 机场订阅，或者自己的代理节点
- 一个静态 IP（SOCKS5 或 HTTP 代理）。没有也能用，此时出口是机场节点的 IP

![Mac 版](docs/zh/mac.png)

<details>
<summary><b>更多截图：Windows、Android</b></summary>

![Windows 版](docs/zh/windows.png)

| 仪表盘 | 选择出口 | 配置 | 设置 |
|---|---|---|---|
| ![仪表盘](docs/zh/home.png) | ![选择出口](docs/zh/nodes.png) | ![配置](docs/zh/config.png) | ![设置](docs/zh/settings.png) |

</details>

**目录**：[功能](#功能) · [下载和安装](#下载和安装) · [开始使用](#开始使用) · [流量怎么走](#流量怎么走) · [常见问题](#常见问题) · [隐私](#隐私) · [编译](#编译) · [反馈和参与](#反馈和参与)

## 功能

- **固定出口**：换节点不换 IP。静态 IP 可以逐项填写、整串粘贴或扫码。
- **自动选线**：每个机场节点都连同静态 IP 一起测速，默认用延时最低的，也可以固定某一个。连接期间约每 5 分钟重测一次，安卓版只在亮屏时测。
- **断线保护**：链路断开时拦住流量，不改用机场的 IP，也不直连，恢复后自动放行。
- **全局代理**：默认打开虚拟网卡，设备上的所有应用都走代理链，不用逐个设置。
- **多种导入方式**：订阅链接、节点链接、二维码、本地文件、手动填写。可以保存多份配置。
- **热点共享（安卓）**：连接手机热点的设备也走这条链，不需要 root。见 [热点共享](docs/zh/hotspot.md)。
- **出口信息**：显示出口 IP 的国家、位置、服务商、自治域和时区。
- **界面**：中文和英文，浅色和深色，默认跟随系统。三个平台是同一套界面。

支持的协议：Shadowsocks、ShadowsocksR、VMess、VLESS、Trojan、Hysteria、Hysteria2、TUIC、AnyTLS、SOCKS5、HTTP / HTTPS、Snell、WireGuard、Mieru、SSH。

## 下载和安装

到 [Releases](https://github.com/NIXNAUG/Flow/releases/latest) 下载最新版。

| 系统 | 文件 | 要求 |
|---|---|---|
| Android | `Flow-版本号.apk` | Android 8.0 及以上，64 位 ARM |
| Windows | `Flow-Setup-版本号.exe` | Windows 10 及以上，64 位（x64），需要管理员权限 |
| macOS | `Flow-版本号.dmg` | macOS 13 及以上，Apple 芯片（不支持 Intel） |

Windows 和 Mac 的安装包没有付费的代码签名，第一次打开会被系统拦一下。请先确认文件是从本仓库下载的，再按下面的步骤放行。

### Android

打开 apk 安装。系统提示时，允许浏览器或文件管理器安装应用。在 Android 16 和 17 上测试过。

### Windows

1. 运行安装程序。出现「Windows 已保护你的电脑」时，点「更多信息」，再点「仍要运行」。
2. 每次打开 Flow，系统都会请求管理员权限，建立虚拟网卡需要它。

### macOS

1. 打开 dmg，把 Flow 拖进「应用程序」，再从「应用程序」里打开。
2. 被系统拦住时，到「系统设置 → 隐私与安全性」，在最下面点「仍要打开」。
3. 输入开机密码，安装建立虚拟网卡用的后台程序。以后打开和重启都不用再输，更新后要再输一次。

在 macOS 27 上测试过。

## 开始使用

1. 先退出其他 VPN 和代理软件。
2. 打开「配置」，在「代理」里添加机场订阅或节点。
3. 在「静态 IP」里填写出口，没有就留空。
4. 回到「仪表盘」，点启动按钮。安卓第一次启动时要允许建立 VPN 连接。

连接后，仪表盘显示当前出口 IP 和所在地，核对它是不是你的静态 IP。所有线路都不通时不会连接，并提示问题出在机场节点还是静态 IP。

静态 IP 支持这些写法，粘贴后会自动识别：

```text
IP:端口:用户名:密码
用户名:密码@IP:端口
socks5://用户名:密码@IP:端口
https://用户名:密码@IP:端口
```

`ss://`、`vmess://`、`vless://`、`trojan://` 等节点链接也可以作为出口。

## 流量怎么走

```mermaid
flowchart LR
    A[本机应用] -->|虚拟网卡| C[Flow]
    B[热点设备<br>仅安卓] --> C
    C --> D[机场节点]
    D --> E[静态 IP]
    E --> F[网站]
```

填写静态 IP 后：

| 流量 | 处理方式 |
|---|---|
| 局域网地址、`.local`、`.lan` | 直连 |
| 其他所有网站 | 机场节点 → 静态 IP |
| DNS 查询 | 经代理链走 DoH（`1.1.1.1`、`8.8.8.8`） |
| QUIC（UDP 443） | 拒绝，浏览器会改用 TCP |
| 静态 IP 不支持的 UDP | 拒绝 |
| 链路断开期间的流量 | 拒绝，恢复后自动放行 |

### 断线保护的范围

- 只保护进入 Flow 的流量。关闭虚拟网卡后，没有使用代理的应用会直接联网。
- Flow 停止、退出或意外关闭后，设备恢复直接联网。Mac 版的后台程序意外退出时会自动重启，先挡住流量再恢复连接，重启前有短暂空档。安卓可以在系统的 VPN 设置里为 Flow 打开「始终开启的 VPN」和「屏蔽未使用 VPN 的所有连接」。打开后，Flow 停止时手机无法上网。
- 有应用在联网时，线路断开后一般 15 秒内显示「链路中断」。没有应用联网时，要等下一次重测，可能要几分钟；Mac 版约每 30 秒检查一次。流量从断开时起就已经被拦住。
- 新的订阅或设置有问题时，Flow 继续使用原来的配置，并给出提示，不会断开。

### 关闭虚拟网卡

虚拟网卡默认打开，设备上的所有应用都走代理链。在仪表盘关闭后：

- **Android**：只有把代理设为 `127.0.0.1:7890`（HTTP 或 SOCKS5）的应用走代理链，其他应用使用手机自己的网络。热点共享不受影响。
- **Windows 和 macOS**：改用系统代理。浏览器等遵循系统代理的程序走代理链，其他程序直接联网。停止或退出时还原原来的系统代理设置。

## Windows 版说明

- 关闭窗口后，Flow 留在任务栏右侧的托盘区继续运行。左键点图标打开窗口，右键查看状态、启动、停止或退出。不需要时，在「设置」里关闭「关闭窗口后继续运行」。
- 同一时间只能有一个代理软件使用虚拟网卡。启动 Flow 前，先退出 Clash Verge 等同类软件。
- 端口 `7890` 被占用时会换用其他端口。关闭虚拟网卡后，仪表盘的「虚拟网卡」一栏显示实际端口。

## Mac 版说明

- 关闭窗口后，Flow 留在屏幕顶部的菜单栏继续运行，代理不断开。点菜单栏图标可以打开、停止或退出。
- 代理在后台程序里运行。窗口意外退出时代理不受影响；后台程序意外退出时会自动重启，先挡住流量，再恢复连接。
- 启动 Flow 前，先退出其他 VPN 和代理软件。
- 卸载时先在「设置」里点「卸载后台程序」，再把 Flow 拖进废纸篓。订阅和静态 IP 留在 `/Library/Application Support/Flow`。

## 常见问题

<details>
<summary><b>开着 Flow 打不开公司或学校的内部网站</b></summary>

内部网址通常只有内部的 DNS 认得，而 Flow 的 DNS 查询走代理链，所以解析不了。用内网 IP（如 `10.x`、`192.168.x`）可以直接打开。只能用网址访问时，先停止 Flow。

Flow 只改变出口 IP，不能代替公司的 VPN 接入内网。

</details>

<details>
<summary><b>酒店、机场的 Wi-Fi 连上后不能用</b></summary>

这类 Wi-Fi 一般要先在网页上登录。停止 Flow，登录好以后再启动。

</details>

<details>
<summary><b>提示「机场节点是通的，但都连不上静态 IP」</b></summary>

检查静态 IP 的类型、地址、端口、用户名和密码，确认没有过期。有些服务商限制来源地区，可以换一个地区的机场节点再试。

</details>

<details>
<summary><b>没有使用延时最低的线路</b></summary>

可能固定了某个节点。在「代理」页点「自动用延时最低的组合」，恢复自动选择。

</details>

<details>
<summary><b>订阅里的节点少了几个</b></summary>

名称里含有「流量」「到期」「官网」「Traffic」「Reset」等字样的节点会被当作机场的提示信息，不显示。名称是 `DIRECT`、`REJECT`、`GLOBAL` 等代理核心保留名字的节点也不显示。

</details>

<details>
<summary><b>安卓：切到后台后断开</b></summary>

部分系统会冻结后台应用。允许 Flow 在后台运行，并在系统设置中打开自启动权限。

</details>

<details>
<summary><b>安卓：热点配对没有通知，或提示热点进不了代理</b></summary>

见 [热点共享](docs/zh/hotspot.md#常见问题)。

</details>

<details>
<summary><b>Windows：提示另一个代理软件的虚拟网卡开着</b></summary>

两个虚拟网卡会互相抢流量。退出另一个代理软件，或关闭它的 TUN 模式，再启动 Flow。

</details>

<details>
<summary><b>Windows：虚拟网卡没有打开</b></summary>

查看日志 `%LOCALAPPDATA%\Flow\flow.log`。常见原因是安全软件拦截了网卡驱动。

</details>

## 隐私

Flow 没有自己的服务器，不收集数据。订阅、节点和静态 IP 只保存在本机：安卓版在应用的私有目录，不参与系统备份；Windows 版在 `%LOCALAPPDATA%\Flow`；Mac 版在 `/Library/Application Support/Flow`，只有系统管理员能读。

除了转发你的流量，Flow 只在以下情况联网：

| 用途 | 地址 | 走不走代理链 |
|---|---|---|
| 更新订阅 | 你填写的链接 | 先直接下载，失败后再走代理链。订阅服务商会看到你的真实 IP；Windows 版和 Mac 版在虚拟网卡打开并连接时走代理链 |
| 测速 | `www.gstatic.com` | 走。线路全部不通时，会绕过静态 IP 单独测机场节点，用来判断问题在哪一边 |
| DNS | `1.1.1.1`、`8.8.8.8` | 走 |
| 解析机场节点和局域网的域名 | `223.5.5.5`、`1.1.1.1`、系统 DNS | 不走 |
| 查询出口 IP | `api.ip.sb`、`ipwho.is`、`ipapi.co`、`ipinfo.io`、`api.ipify.org`，依次尝试 | 走 |
| 检查更新 | GitHub，可以关闭 | 连接时先走，失败后直连 |

Windows 版和 Mac 版的日志只保存在本机，会记录连接失败的域名。

## 编译

见 [编译和项目结构](docs/zh/building.md)。

## 反馈和参与

遇到问题或有建议，到 [Issues](https://github.com/NIXNAUG/Flow/issues) 提出，写明系统版本、Flow 版本和操作步骤。**先去掉截图和日志里的订阅链接、静态 IP 账号和密码。**

欢迎提交 Pull Request。界面由三个平台共用，改动 `assets/index.html` 时请考虑到每个平台。改动 `windows/` 后先运行 [自带测试](docs/zh/building.md#windows)。

## 许可与致谢

本项目以 [GPL-3.0](LICENSE) 许可发布。代理核心是 [mihomo](https://github.com/MetaCubeX/mihomo)，取自 FlClash 0.9.5。

| 项目 | 许可 | 用途 |
|---|---|---|
| [FlClash](https://github.com/chen08209/FlClash) 0.9.5 | GPL-3.0 | 安卓版的代理核心 `libclash.so` 及其 Java 接口，未修改；Windows 版和 Mac 版编入同一版本的 [mihomo](https://github.com/chen08209/Clash.Meta) 源码 |
| [jsQR](https://github.com/cozmo/jsQR) 1.4.0 | Apache-2.0 | 二维码识别，未修改 |
| [country-flag-icons](https://gitlab.com/catamphetamine/country-flag-icons) 1.6.22 | MIT | 国旗图标 |
| [go-webview2](https://github.com/jchv/go-webview2) | MIT | Windows 版的窗口 |
| [Wintun](https://www.wintun.net/) | 见其许可 | Windows 版的虚拟网卡驱动，由 mihomo 附带 |
| [prism_ui](https://github.com/chen08209/prism_ui) | GPL-3.0 | 底栏动画参数 |
| [Shizzi](https://github.com/carlelieser/shizzi) | MIT | 热点实现思路 |
| [v2rayNG #5903](https://github.com/2dust/v2rayNG/pull/5903) | GPL-3.0 | 热点实现思路 |

安装包里各组件的许可全文见 [THIRD_PARTY.txt](assets/THIRD_PARTY.txt)，在 App 的「设置」→「第三方许可」里也能看到。

无线调试的配对与连接协议依据 AOSP adb 和 BoringSSL SPAKE2 实现。

使用时请遵守所在地的法律法规。
