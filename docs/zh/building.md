# 编译和项目结构

[English](../building.md) | 中文 | [返回首页](../../README_ZH.md)

## Android

项目不使用 Gradle，由 `tools/Build.java` 完成编译、打包和签名。

### 准备

- JDK 17 及以上
- Android SDK：`build-tools` 34 及以上、`platforms;android-34` 及以上。不在默认位置时设置 `ANDROID_HOME`，或使用 `--sdk` 指定
- [FlClash](https://github.com/chen08209/FlClash/releases) 0.9.5 的 Android arm64 安装包，重命名为 `base.apk`，放在项目目录或上一级目录。编译时只提取其中的 `lib/arm64-v8a/libclash.so`
- 签名密钥 `flow.jks`，密钥库密码与密钥密码一致

打包时会核对 `base.apk` 的 SHA-256，不一致就停下：

```text
a5b6d3a59f307c1689b96b757086c59ecd8f3addd99cbc707999db7fba08bd06
```

### 打包

```bash
# 生成签名密钥，只需一次
keytool -genkeypair -keystore flow.jks -alias app -keyalg RSA -keysize 2048 -validity 10000

# macOS / Linux
KEY_PASS=你的密码 java tools/Build.java
```

```powershell
# Windows PowerShell
$env:KEY_PASS = "你的密码"
java tools/Build.java
```

安装包输出到 `build/Flow.apk`。

> 默认不带静态 IP。加 `--private` 会把 `private.properties` 里的静态 IP、用户名和密码写进安装包，只能自己用，不要发给别人。

| 参数 | 作用 |
|---|---|
| `--private` | 写入 `private.properties` 中的静态 IP，打成自用包 |
| `--public` | 不写入静态 IP，和默认一样 |
| `--debug` | 生成可调试的安装包 |
| `--install` | 打包后通过 adb 安装并打开 |
| `--base`、`--sdk`、`--platform`、`--key`、`--out` | 指定对应文件或目录 |
| `--aidl` | 修改 `.aidl` 后重新生成接口代码 |

自行签名的版本无法安装官方更新，请在「设置」中关闭「自动检查更新」，或修改 `Updater.java` 中的 `REPO`。

## Windows

需要 [Go](https://go.dev/dl/) 1.27 及以上，制作安装包还需要 [NSIS](https://nsis.sourceforge.io/) 3。

```powershell
powershell -ExecutionPolicy Bypass -File windows\build.ps1
```

程序输出到 `build/Flow.exe`，安装了 NSIS 时还会生成 `build/Flow-Setup-版本号.exe`。在 Linux 或 macOS 上用 `sh windows/build.sh` 交叉编译。

## macOS

需要一台 Apple 芯片的 Mac、[Go](https://go.dev/dl/) 1.27 及以上和苹果命令行工具（`xcode-select --install`）。窗口部分用到系统框架，只能在 Mac 上编译。

双击 `macos/build-dmg.command`，或者运行：

```bash
bash macos/build.sh
```

安装包输出到 `build/Flow-版本号.dmg`。默认使用临时签名。有苹果开发者账号时，用环境变量 `FLOW_SIGN` 指定证书，用 `FLOW_NOTARY` 指定钥匙串里的公证配置。

## 测试

```bash
# Windows 和 Mac 的代码，在项目目录里运行
go test -tags "with_gvisor no_tailscale no_zerotier no_easytier" ./windows

# 安卓的连接逻辑，在电脑上用模拟的核心运行
bash dev/service-sim/run.sh
```

两者都包含按真实时间进行的测试：断开节点或静态 IP，检查有没有流量直连。它们使用本机的假服务器，不需要节点，也不需要联网。其他脚本见 [dev/README.md](../../dev/README.md)。

Mac 防火墙的测试需要 root 和网络，默认跳过。先停止 Flow 和其他 VPN，编译后用 `sudo` 运行，期间其他程序约有 20 秒上不了网：

```bash
go test -c -tags "with_gvisor no_tailscale no_zerotier no_easytier" -o build/flow.test ./windows
sudo build/flow.test -test.run TestShieldReal -test.v
```

Windows 的同名测试需要管理员权限和网络，同样默认跳过。先停止 Flow 和其他 VPN，再用管理员身份打开 PowerShell 运行：

```powershell
$env:FLOW_SHIELD_REAL = "1"
go test -tags "with_gvisor no_tailscale no_zerotier no_easytier" -run TestShieldReal -v ./windows
```

## 可复现构建

`Flow.exe` 可以复现：源码和 Go 版本相同时，不管放在哪个目录，`windows/build.sh` 编译出的文件都一样。从 26.4.1 起，发布页的 `SHA256SUMS` 除了安装包，还会列出 `Flow.exe` 的 SHA-256，发布说明会写明 Go 版本。核对时，从对应的标签编译，再检查自己的 `build/Flow.exe`，或已安装的 `C:\Program Files\Flow\Flow.exe`。

安装程序、dmg 和 apk 含有时间或签名，不能逐字节对比。apk 可以对比里面的文件。

## 实现方式

每个机场节点对应一份静态 IP 出站，通过 mihomo 的 `dialer-proxy` 指向该节点。测速请求走完整条链路，所以列表里的延时就是实际使用时的延时。

各平台使用同一套界面和同一版本的代理核心。Mac 版的后台程序以 root 运行，只接受 root 和当前登录用户的调用。Windows 版和 Mac 版的界面由本机服务提供，只监听 `127.0.0.1`，地址里带随机口令。安卓热点助手的接口只接受 shell（uid 2000）和 root（uid 0）的调用。

## 项目结构

| 路径 | 说明 |
|---|---|
| `src/io/github/nixnaug/flow/ChainConfig.java` | 代理链、分流规则与 DNS |
| `src/io/github/nixnaug/flow/Pairing.java` | 线路测速与选择 |
| `src/io/github/nixnaug/flow/ProxyService.java` | VPN 与前台服务 |
| `src/io/github/nixnaug/flow/Share.java`、`HotspotShell.java` | 热点接管与开关 |
| `src/io/github/nixnaug/flow/Helper.java`、`adb/` | 热点助手的配对与启动 |
| `src/io/github/nixnaug/flow/Updater.java` | 更新检查与签名核对 |
| `windows/` | Windows 版：窗口、系统代理、代理链与安装脚本 |
| `windows/*_darwin.*`、`macos/` | Mac 版：后台程序、窗口与打包脚本 |
| `assets/index.html` | 界面，各平台共用 |
| `libs/core-iface.dex` | `libclash.so` 的 Java 接口 |
| `tools/Build.java` | 安卓打包工具 |
| `dev/` | 测试脚本，见 [dev/README.md](../../dev/README.md) |
