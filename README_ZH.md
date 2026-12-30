# Flow

[English](README.md) | 中文

安卓链式代理应用。流量先经过机场节点，再从你自己的静态 IP 出去；不填静态 IP 时，直接从机场节点出去。

手机本机和连接手机热点的设备都可以走这条链路，不需要 root。

| 仪表盘 | 选择出口 | 配置 |
|---|---|---|
| ![仪表盘](docs/home.png) | ![选择出口](docs/nodes.png) | ![配置](docs/config.png) |

## 功能

- **代理链**：手机 → 机场节点 → 静态 IP → 网站。每个节点都和静态 IP 组合起来测整条链路的延时，默认自动用最快的，也可以固定用某一个。
- **不漏流量**：填了静态 IP 后，国内外网站都走静态 IP，只有局域网直连，不做绕过大陆分流，DNS 也经代理加密解析。链路断开时拦住流量，不会改用机场 IP 或直连。
- **静态 IP**：支持 SOCKS5（可选 TLS）、HTTP、HTTPS，或任意节点链接。支持整串粘贴（如 `IP:端口:用户名:密码`）、扫码或手动填写。
- **代理配置**：支持订阅链接、节点链接、二维码、本地配置文件，以及手动填写单个节点。可以保存多份配置，随时切换。
- **手机热点（可选）**：
  - 自动：设备连上热点直接走代理，什么都不用填；每台手机配对一次即可。断开代理时会先关热点再断代理。
  - 手动：不用配对，每台设备在 Wi-Fi 设置里填一次 HTTP 代理（`flow.local:7890` 或热点 IP）；未填代理的设备仍会直接走手机网络。
- **应用内更新**：打开应用时检查 GitHub Release，由你决定是否更新，可关闭。

支持的协议：Shadowsocks、ShadowsocksR、VMess、VLESS、Trojan、Hysteria、Hysteria2、TUIC、AnyTLS、SOCKS5、HTTP / HTTPS、Snell、WireGuard、SSH。

## 安装与系统要求

到 [Releases](https://github.com/NIXNAUG/Flow/releases/latest) 下载最新的 `.apk` 安装。

- 仅支持 64 位 ARM 手机（`arm64-v8a`），安卓 8 及以上
- 自动热点一般需要安卓 13 及以上

在安卓 16 和安卓 17 上测试过，自动热点目前只在安卓 17 上测试过。

## 使用

1. 在「配置」里添加代理：扫码、粘贴链接、导入文件或手动填写。
2. 有静态 IP 的话，在「静态 IP」里填上；不需要就留空。
3. 回到「仪表盘」，点启动按钮并允许 VPN。

### 自动热点配对

安卓不允许普通应用接管热点流量，需要借系统的「无线调试」启动一个助手进程。每台手机配对一次：

1. 打开「手机热点」开关，选择「自动」，按界面列出的步骤完成准备（允许后台运行、连上任意 Wi-Fi、允许通知、打开开发者选项）。
2. 打开「无线调试」，点「无线调试」这几个字进去（不要只点右侧开关），再点「使用配对码配对设备」（部分机型叫「输入配对码配对设备」），记下 6 位数字。
3. 保持该窗口不关，下拉通知栏，在「Flow」的通知里填入 6 位配对码。

注意：

- 打开无线调试需要连着 Wi-Fi（系统限制），配对完成后可以断开。
- 手机重启后，需要再连一次任意 Wi-Fi，助手才能重新启动。
- 「USB 调试」会保持打开，助手依赖它维持运行；不用热点时可以自行关闭。

## 自己编译

不使用 Gradle，单个 Java 文件完成打包。需要：

- JDK 17 及以上
- Android SDK：`build-tools` 34 及以上、`platforms;android-34` 及以上（不在默认位置时设置 `ANDROID_HOME` 或传入 `--sdk`）
- [FlClash](https://github.com/chen08209/FlClash/releases) 0.9.5 的安卓 arm64 安装包，改名为 `base.apk` 放在项目目录（或上一级目录），编译时只从里面提取 `lib/arm64-v8a/libclash.so`。
  SHA-256：`a5b6d3a59f307c1689b96b757086c59ecd8f3addd99cbc707999db7fba08bd06`
- 自己的签名密钥，命名为 `flow.jks`（密钥库密码与别名密码一致），密码通过环境变量 `KEY_PASS` 传入

生成密钥并打包：

```bash
keytool -genkeypair -keystore flow.jks -alias app -keyalg RSA -keysize 2048 -validity 10000

# macOS / Linux
KEY_PASS=你的密码 java tools/Build.java --public
```

Windows PowerShell：

```powershell
$env:KEY_PASS = "你的密码"
java tools/Build.java --public
```

安装包输出在 `build/Flow.apk`。自己签名打包的版本与应用内更新校验的官方签名不同，可在「配置」里关闭「自动检查更新」（或修改 `Updater.java` 中的 `REPO`）。

### 主要目录与文件

| 位置 | 作用 |
|---|---|
| `src/io/github/nixnaug/flow/ChainConfig.java` | 代理链、分流规则与 DNS |
| `src/io/github/nixnaug/flow/ProxyService.java` | VPN 与常驻服务 |
| `src/io/github/nixnaug/flow/Share.java`、`HotspotShell.java` | 热点接管与开关 |
| `src/io/github/nixnaug/flow/Helper.java`、`adb/` | 热点助手的无线调试配对与启动 |
| `src/io/github/nixnaug/flow/Updater.java` | GitHub Release 更新检查与签名校验 |
| `assets/index.html` | 本地界面（单文件） |
| `libs/core-iface.dex` | 来自 FlClash 0.9.5 的 `libclash.so` Java 接口，未修改 |
| `tools/Build.java` | 打包脚本 |
| `dev/` | 模拟与测试脚本 |

## 隐私

应用没有自己的服务器，不收集任何数据。所有配置仅保存在手机本地且禁止系统云备份；内置界面完全离线，不加载外部资源。

应用仅在以下情况联网：

- 下载你填写的订阅链接
- 测延时（`gstatic.com`）与加密 DNS（经代理走 `1.1.1.1` / `8.8.8.8`，节点域名解析走 `223.5.5.5` / `1.1.1.1`）
- 查询当前出口 IP（`api.ipify.org`、`ipinfo.io`、`ifconfig.me`）
- 到 GitHub API 检查新版本（可关闭）

## 来源和许可

本项目按 [GPL-3.0](LICENSE) 发布，使用或参考了以下项目：

- [FlClash](https://github.com/chen08209/FlClash) 0.9.5（GPL-3.0）：代理核心 `libclash.so` 及 Java 接口 `libs/core-iface.dex`，未修改
- [Shizuku-API](https://github.com/RikkaApps/Shizuku-API)（MIT）：位于 `third/shizuku`，为兼容编译工具改写了部分 lambda
- [jsQR](https://github.com/cozmo/jsQR) 1.4.0（Apache-2.0）：位于 `assets/jsqr.js`，未修改
- [prism_ui](https://github.com/chen08209/prism_ui)（GPL-3.0）：底栏的弹簧动画参数
- 热点的实现思路参考了 [Shizzi](https://github.com/carlelieser/shizzi)（MIT）和 [v2rayNG #5903](https://github.com/2dust/v2rayNG/pull/5903)（GPL-3.0）
- 无线调试配对与连接协议（`adb/`）依据 AOSP adb 与 BoringSSL SPAKE2 规范自行实现

请遵守所在地的法律法规。
