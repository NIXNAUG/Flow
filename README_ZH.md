<div align="center">

<img src="docs/icon.png" width="96" alt="Flow">

# Flow

Android 和 Windows 链式代理客户端，支持固定静态 IP 出口。安卓版可共享热点，无需 root

[![Release](https://img.shields.io/github/v/release/NIXNAUG/Flow)](https://github.com/NIXNAUG/Flow/releases/latest)
[![License](https://img.shields.io/badge/license-GPL--3.0-blue)](LICENSE)
![Android](https://img.shields.io/badge/Android-8.0%2B-3DDC84)
![Windows](https://img.shields.io/badge/Windows-10%2B-0078D4)

[English](README.md) | 中文

</div>

## 简介

Flow 把机场节点和你自己的静态 IP 串成一条代理链：流量先经过机场节点，再从静态 IP 出去，目标网站看到的始终是静态 IP。不填静态 IP 时，流量直接从机场节点出去。

安卓版和 Windows 版使用同一套界面和同一份代理核心。安卓版还能让连接手机热点的设备使用这条链路。代理核心为 [mihomo](https://github.com/MetaCubeX/mihomo)，取自 FlClash 0.9.5。

| 仪表盘 | 选择出口 | 配置 | 设置 |
|---|---|---|---|
| ![仪表盘](docs/zh/home.png) | ![选择出口](docs/zh/nodes.png) | ![配置](docs/zh/config.png) | ![设置](docs/zh/settings.png) |

![Windows 版](docs/zh/windows.png)

## 目录

- [功能](#功能)
- [工作原理](#工作原理)
- [系统要求](#系统要求)
- [安装](#安装)
- [使用](#使用)
- [热点共享](#热点共享)
- [常见问题](#常见问题)
- [编译](#编译)
- [项目结构](#项目结构)
- [隐私与安全](#隐私与安全)
- [许可与致谢](#许可与致谢)

## 功能

| 功能 | 说明 |
|---|---|
| 代理链 | 每个机场节点都与静态 IP 组合，测的是整条链路的延时，默认使用最低的，也可以固定某个节点 |
| 自动重测 | 连接后亮屏时约每 5 分钟重测一次，最低的组合变化时自动切换 |
| 断线保护 | 链路中断时拦截流量，不改用机场 IP，也不直连 |
| 静态 IP | SOCKS5、SOCKS5 over TLS、HTTP、HTTPS，或任意受支持的节点链接 |
| 代理配置 | 订阅链接、节点链接、二维码、本地文件、手动填写；可保存多份并切换 |
| IP 信息 | 显示出口 IP 的国家、位置、服务商、自治域和时区，每 300 秒刷新，IP 可隐藏 |
| 热点共享（安卓） | 自动模式下，连接热点的设备无需设置；手动模式使用 HTTP 代理 |
| 虚拟网卡 | 默认接管设备上的所有应用，可关闭 |
| 界面 | 浅色 / 深色，中文 / 英文，默认跟随系统 |
| 应用内更新 | 从 GitHub Releases 获取，安装前核对签名或校验值，可关闭 |

**支持的协议：** Shadowsocks、ShadowsocksR、VMess、VLESS、Trojan、Hysteria、Hysteria2、TUIC、AnyTLS、SOCKS5、HTTP / HTTPS、Snell、WireGuard、Mieru、SSH

## 工作原理

```mermaid
flowchart LR
    A[本机应用] -->|虚拟网卡| C[Flow<br>mihomo 核心]
    B[热点设备<br>仅安卓] -->|热点 TUN| C
    C --> D[机场节点]
    D --> E[静态 IP]
    E --> F[目标网站]
```

每个机场节点对应一份静态 IP 出站，通过 `dialer-proxy` 指向该节点。测速请求走完整条链路，因此列表中的延时就是实际使用时的延时。

填写静态 IP 后，流量按下表处理：

| 流量 | 处理方式 |
|---|---|
| 局域网地址、`.local`、`.lan` | 直连 |
| 国内外网站 | 机场节点 → 静态 IP |
| DNS 查询 | 经代理链走 DoH（`1.1.1.1`、`8.8.8.8`） |
| QUIC（UDP 443） | 拒绝，浏览器会改用 TCP |
| 静态 IP 不支持的 UDP | 拒绝 |
| 链路中断期间的流量 | 拒绝，恢复后自动放行 |

以上规则对进入 Flow 的流量生效。Flow 停止运行后，设备恢复直接联网。

## 系统要求

| 平台 | 要求 |
|---|---|
| Android | Android 8.0 及以上，64 位 ARM（`arm64-v8a`） |
| Android 自动热点 | 一般需要 Android 13 及以上，是否可用取决于机型 |
| Windows | 64 位 Windows 10 及以上（x64），需要管理员权限 |

安卓版已在 Android 16 和 Android 17 上测试，自动热点目前只在 Android 17 上测试过。Windows 版从 26.3 开始提供。

## 安装

从 [Releases](https://github.com/NIXNAUG/Flow/releases/latest) 下载：

- **Android**：`Flow-版本号.apk`
- **Windows**：`Flow-Setup-版本号.exe`，双击安装，桌面和开始菜单会出现 Flow

Windows 安装包没有代码签名，SmartScreen 可能提示「Windows 已保护你的电脑」。确认文件来自本仓库后，点「更多信息」→「仍要运行」。每次打开 Flow 时系统会请求管理员权限，建立虚拟网卡需要它。

## 使用

1. 打开「配置」，在「代理」中添加机场订阅或节点。
2. 在「静态 IP」中填写出口。没有静态 IP 时留空。
3. 回到「仪表盘」，点启动按钮。安卓第一次启动时需要允许建立 VPN 连接。

连接后，仪表盘会显示当前出口 IP 及其归属信息。所有组合都不通时不会建立连接，并提示问题出在机场节点还是静态 IP。

### 静态 IP 格式

可以逐项填写，也可以整串粘贴或扫码：

```text
IP:端口:用户名:密码
用户名:密码@IP:端口
socks5://用户名:密码@IP:端口
https://用户名:密码@IP:端口
```

也可以粘贴 `ss://`、`vmess://`、`vless://`、`trojan://` 等节点链接作为出口。

### 虚拟网卡

虚拟网卡默认打开，设备上的所有应用都走代理链。在仪表盘关闭后：

- **Android**：只有把代理设为 `127.0.0.1:7890`（HTTP 或 SOCKS5）的应用走代理链，其他应用直接使用手机的网络。该设置不影响热点。
- **Windows**：改用系统代理。浏览器等使用系统代理的程序走代理链，其他程序直接联网。停止或退出时还原原来的系统代理设置。

### Windows 使用说明

- 关闭窗口后 Flow 留在右下角的托盘区继续运行。左键点托盘图标打开窗口，右键打开面板，可以查看状态、启动、停止或退出。不需要时在「设置」中关闭「关闭窗口后继续运行」，此后关闭窗口即退出。
- 窗口在托盘时，连接失败、代理链中断和恢复会弹出通知。
- 窗口较宽时菜单在左侧，卡片分两列；窗口较窄时与手机版相同。
- 同一时间只能有一个代理软件使用虚拟网卡。启动 Flow 前请先退出 Clash Verge 等同类软件。
- 端口 `7890` 被占用时会自动换用其他端口，关闭虚拟网卡后，实际端口显示在仪表盘的「虚拟网卡」一栏。

## 热点共享

仅安卓版支持。

| | 自动 | 手动 |
|---|---|---|
| 手机上的准备 | 配对一次 | 无 |
| 每台设备的设置 | 无 | 在 Wi-Fi 设置中填写 HTTP 代理 |
| 未设置代理的设备 | 走代理链 | 直接使用手机的网络 |

手动模式的代理地址为 `flow.local:7890`，或界面上显示的热点 IP。

### 自动模式配对

安卓不允许普通应用接管热点流量，Flow 通过系统的「无线调试」启动一个 shell 权限的助手进程来完成。每台手机只需配对一次：

1. 打开「手机热点」开关，选择「自动」，按界面列出的步骤完成准备。
2. 在开发者选项中打开「无线调试」，点文字进入详情页，再点「使用配对码配对设备」。部分机型称为「输入配对码配对设备」。
3. 保持该窗口打开，下拉通知栏，在 Flow 的通知中填入 6 位配对码。

使用须知：

- 打开无线调试需要连接 Wi-Fi，这是系统限制。配对完成后可以断开。
- 手机重启后，需要再连接一次任意 Wi-Fi，助手才能重新启动。
- 助手依赖「USB 调试」维持运行，配对后会保持打开。不使用热点时可以自行关闭。
- 断开代理时会先关闭热点，再停止代理。

## 常见问题

<details>
<summary><b>提示「机场节点是通的，但都连不上静态 IP」</b></summary>

依次检查静态 IP 的类型、地址、端口、用户名和密码，并确认没有过期。部分静态 IP 服务商会限制来源地区，可以换一个地区的机场节点再试。

</details>

<details>
<summary><b>没有使用延时最低的组合</b></summary>

可能固定了某个节点。在「代理」页点「自动用延时最低的组合」即可恢复自动选择。

</details>

<details>
<summary><b>安卓：切到后台后断开</b></summary>

部分系统会冻结后台应用。请允许 Flow 在后台运行，并在系统设置中打开自启动权限。

</details>

<details>
<summary><b>安卓：配对时没有出现填写配对码的通知</b></summary>

确认已允许 Flow 发送通知，并且配对码窗口没有关闭。关闭窗口后配对码会失效，需要重新获取。

</details>

<details>
<summary><b>安卓：提示热点进不了代理</b></summary>

部分机型的系统不会把热点流量交给测试网络，这类机型无法使用自动模式。Flow 会关闭热点以避免流量直连，请改用手动模式。

</details>

<details>
<summary><b>Windows：提示另一个代理软件的虚拟网卡开着</b></summary>

两个虚拟网卡会互相抢流量。退出另一个代理软件，或关闭它的 TUN 模式，再启动 Flow。

</details>

<details>
<summary><b>Windows：虚拟网卡没有打开</b></summary>

查看日志 `%LOCALAPPDATA%\Flow\flow.log`。常见原因是安全软件拦截了网卡驱动。

</details>

## 编译

### Android

项目不使用 Gradle，由 `tools/Build.java` 完成编译、打包和签名。

#### 准备

- JDK 17 及以上
- Android SDK：`build-tools` 34 及以上、`platforms;android-34` 及以上。不在默认位置时设置 `ANDROID_HOME`，或使用 `--sdk` 指定
- [FlClash](https://github.com/chen08209/FlClash/releases) 0.9.5 的 Android arm64 安装包，重命名为 `base.apk`，放在项目目录或上一级目录。编译时只提取其中的 `lib/arm64-v8a/libclash.so`
- 签名密钥 `flow.jks`，密钥库密码与密钥密码一致

`base.apk` 的 SHA-256：

```text
a5b6d3a59f307c1689b96b757086c59ecd8f3addd99cbc707999db7fba08bd06
```

#### 打包

```bash
# 生成签名密钥，只需一次
keytool -genkeypair -keystore flow.jks -alias app -keyalg RSA -keysize 2048 -validity 10000

# macOS / Linux
KEY_PASS=你的密码 java tools/Build.java --public
```

```powershell
# Windows PowerShell
$env:KEY_PASS = "你的密码"
java tools/Build.java --public
```

安装包输出到 `build/Flow.apk`。

| 参数 | 作用 |
|---|---|
| `--public` | 不写入 `private.properties` 中的静态 IP |
| `--debug` | 生成可调试的安装包 |
| `--install` | 打包后通过 adb 安装并打开 |
| `--base`、`--sdk`、`--platform`、`--key`、`--out` | 指定对应文件或目录 |
| `--aidl` | 修改 `.aidl` 后重新生成接口代码 |

自行签名的版本无法安装官方更新，请在「设置」中关闭「自动检查更新」，或修改 `Updater.java` 中的 `REPO`。

### Windows

需要 [Go](https://go.dev/dl/) 1.27 及以上，制作安装包还需要 [NSIS](https://nsis.sourceforge.io/) 3。

```powershell
powershell -ExecutionPolicy Bypass -File windows\build.ps1
```

程序输出到 `build/Flow.exe`，安装了 NSIS 时还会生成 `build/Flow-Setup-版本号.exe`。在 Linux 或 macOS 上可以用 `sh windows/build.sh` 交叉编译。

## 项目结构

| 路径 | 说明 |
|---|---|
| `src/io/github/nixnaug/flow/ChainConfig.java` | 代理链、分流规则与 DNS |
| `src/io/github/nixnaug/flow/Pairing.java` | 组合测速与选择 |
| `src/io/github/nixnaug/flow/ProxyService.java` | VPN 与前台服务 |
| `src/io/github/nixnaug/flow/Share.java`、`HotspotShell.java` | 热点接管与开关 |
| `src/io/github/nixnaug/flow/Helper.java`、`adb/` | 热点助手的配对与启动 |
| `src/io/github/nixnaug/flow/Updater.java` | 更新检查与签名核对 |
| `windows/` | Windows 版：窗口、系统代理、代理链与安装脚本 |
| `assets/index.html` | 界面，两个平台共用 |
| `libs/core-iface.dex` | `libclash.so` 的 Java 接口 |
| `tools/Build.java` | 安卓打包工具 |
| `dev/` | 测试脚本，见 [dev/README.md](dev/README.md) |

## 隐私与安全

- 没有自己的服务器，不收集任何数据。
- 配置只保存在本机：安卓版在应用的私有目录，不参与系统云备份；Windows 版在 `%LOCALAPPDATA%\Flow`。
- 界面随应用打包，不加载外部资源。
- Windows 版的界面服务只监听本机，访问地址带随机口令。
- 热点助手的接口只接受 shell（uid 2000）和 root（uid 0）的调用。

应用只在以下情况联网：

| 用途 | 地址 |
|---|---|
| 更新订阅 | 你填写的链接 |
| 测速 | `www.gstatic.com` |
| 域名解析 | `1.1.1.1`、`8.8.8.8`（经代理链）；`223.5.5.5`、`1.1.1.1`（解析节点域名） |
| 查询出口 IP 和归属信息 | `api.ip.sb`、`ipwho.is`、`ipapi.co`、`ipinfo.io`、`api.ipify.org`（经代理链，依次尝试） |
| 检查更新 | GitHub，可关闭 |

Windows 版的日志只保存在本机，会记录连接失败的域名。提交 Issue 时，请先去掉日志和截图中的订阅链接、静态 IP 账号和密码。

## 许可与致谢

本项目以 [GPL-3.0](LICENSE) 许可发布。

| 项目 | 许可 | 用途 |
|---|---|---|
| [FlClash](https://github.com/chen08209/FlClash) 0.9.5 | GPL-3.0 | 安卓版的代理核心 `libclash.so` 及其 Java 接口，未修改；Windows 版编入同一版本的 [mihomo](https://github.com/chen08209/Clash.Meta) 源码 |
| [jsQR](https://github.com/cozmo/jsQR) 1.4.0 | Apache-2.0 | 二维码识别，未修改 |
| [country-flag-icons](https://gitlab.com/catamphetamine/country-flag-icons) 1.6.22 | MIT | 国旗图标 |
| [go-webview2](https://github.com/jchv/go-webview2) | MIT | Windows 版的窗口 |
| [Wintun](https://www.wintun.net/) | 见其许可 | Windows 版的虚拟网卡驱动，由 mihomo 附带 |
| [prism_ui](https://github.com/chen08209/prism_ui) | GPL-3.0 | 底栏动画参数 |
| [Shizzi](https://github.com/carlelieser/shizzi) | MIT | 热点实现思路 |
| [v2rayNG #5903](https://github.com/2dust/v2rayNG/pull/5903) | GPL-3.0 | 热点实现思路 |

无线调试的配对与连接协议依据 AOSP adb 和 BoringSSL SPAKE2 实现。

使用时请遵守所在地的法律法规。
