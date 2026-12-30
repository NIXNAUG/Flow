<div align="center">

<img src="docs/icon.png" width="96" alt="Flow">

# Flow

Chain proxy client for Android and Windows with a fixed static IP exit. The Android version can share its hotspot, no root required.

[![Release](https://img.shields.io/github/v/release/NIXNAUG/Flow)](https://github.com/NIXNAUG/Flow/releases/latest)
[![License](https://img.shields.io/badge/license-GPL--3.0-blue)](LICENSE)
![Android](https://img.shields.io/badge/Android-8.0%2B-3DDC84)
![Windows](https://img.shields.io/badge/Windows-10%2B-0078D4)

English | [中文](README_ZH.md)

</div>

## Overview

Flow links your proxy nodes and your own static IP into one chain. Traffic enters through a proxy node and leaves from the static IP, so the destination always sees the static IP. If no static IP is set, traffic leaves directly from the proxy node.

The Android and Windows versions share the same interface and proxy core. On Android, devices connected to the phone's hotspot can use the chain as well. The proxy core is [mihomo](https://github.com/MetaCubeX/mihomo), taken from FlClash 0.9.5.

| Dashboard | Exit Selection | Config | Settings |
|---|---|---|---|
| ![Dashboard](docs/home.png) | ![Exit Selection](docs/nodes.png) | ![Config](docs/config.png) | ![Settings](docs/settings.png) |

![Windows version](docs/windows.png)

## Contents

- [Features](#features)
- [How It Works](#how-it-works)
- [Requirements](#requirements)
- [Installation](#installation)
- [Usage](#usage)
- [Hotspot Sharing](#hotspot-sharing)
- [Troubleshooting](#troubleshooting)
- [Building](#building)
- [Project Layout](#project-layout)
- [Privacy and Security](#privacy-and-security)
- [License and Credits](#license-and-credits)

## Features

| Feature | Description |
|---|---|
| Proxy chain | Each node is combined with the static IP and tested end to end. The lowest-latency route is used by default; a node can also be pinned |
| Periodic re-testing | Routes are re-tested about every 5 minutes while connected with the screen on. Flow switches when another route becomes the lowest |
| Fail closed | If the chain drops, traffic is blocked. It does not fall back to the node IP or a direct connection |
| Static IP | SOCKS5, SOCKS5 over TLS, HTTP, HTTPS, or any supported proxy URI |
| Profiles | Subscription URLs, proxy URIs, QR codes, local files, and manual entry. Multiple profiles can be saved |
| IP information | Country, location, ISP, ASN, and time zone of the exit IP, refreshed every 300 seconds. The IP can be hidden |
| Hotspot sharing (Android) | Auto mode needs no setup on connected devices; manual mode uses an HTTP proxy |
| Virtual adapter | Covers all apps on the device by default. Can be turned off |
| Interface | Light and dark, English and Chinese. Follows the system by default |
| In-app updates | Fetched from GitHub Releases, with a signature or checksum check before installation. Can be turned off |

**Supported protocols:** Shadowsocks, ShadowsocksR, VMess, VLESS, Trojan, Hysteria, Hysteria2, TUIC, AnyTLS, SOCKS5, HTTP / HTTPS, Snell, WireGuard, Mieru, SSH

## How It Works

```mermaid
flowchart LR
    A[Local apps] -->|Virtual adapter| C[Flow<br>mihomo core]
    B[Hotspot devices<br>Android only] -->|Hotspot TUN| C
    C --> D[Proxy node]
    D --> E[Static IP]
    E --> F[Destination]
```

Flow creates one static IP outbound per proxy node and points it at that node with `dialer-proxy`. Test requests travel the whole chain, so the latency in the list is the latency of the route in use.

With a static IP set, traffic is handled as follows:

| Traffic | Handling |
|---|---|
| LAN addresses, `.local`, `.lan` | Direct |
| All other destinations | Proxy node → Static IP |
| DNS queries | DoH through the chain (`1.1.1.1`, `8.8.8.8`) |
| QUIC (UDP 443) | Rejected; browsers fall back to TCP |
| UDP not supported by the static IP | Rejected |
| Any traffic while the chain is down | Rejected until the chain recovers |

These rules apply to traffic that enters Flow. When Flow is stopped, the device goes back to its direct connection.

## Requirements

| Platform | Requirement |
|---|---|
| Android | Android 8.0 or later, 64-bit ARM (`arm64-v8a`) |
| Android auto hotspot | Generally Android 13 or later; availability depends on the device |
| Windows | 64-bit Windows 10 or later (x64), administrator rights |

The Android version has been tested on Android 16 and Android 17; auto hotspot has so far been tested on Android 17 only. The Windows version is available from 26.3.

## Installation

Download from [Releases](https://github.com/NIXNAUG/Flow/releases/latest):

- **Android**: `Flow-<version>.apk`
- **Windows**: `Flow-Setup-<version>.exe`. Run it to install; Flow appears on the desktop and in the Start menu

The Windows installer is not code-signed, so SmartScreen may show "Windows protected your PC". After confirming the file came from this repository, click **More info**, then **Run anyway**. Windows asks for administrator rights each time Flow opens, because creating the virtual adapter requires them.

## Usage

1. Open **Config** and add a subscription or node under **Proxies**.
2. Enter the exit under **Static IP**. Leave it empty if you do not have one.
3. Return to **Dashboard**, and tap the start button. On Android, allow the VPN connection the first time.

Once connected, the dashboard shows the current exit IP and where it is registered. If no route works, Flow does not connect and reports whether the proxy nodes or the static IP is at fault.

### Static IP Formats

Fill in the fields one by one, or paste or scan a full string:

```text
IP:port:user:password
user:password@IP:port
socks5://user:password@IP:port
https://user:password@IP:port
```

Proxy URIs such as `ss://`, `vmess://`, `vless://`, and `trojan://` can also be used as the exit.

### Virtual Adapter

The virtual adapter is on by default, and every app on the device uses the chain. When it is turned off on the **Dashboard**:

- **Android**: Only apps whose proxy is set to `127.0.0.1:7890` (HTTP or SOCKS5) use the chain. Other apps use the phone's direct connection. Hotspot sharing is not affected.
- **Windows**: Flow uses the system proxy instead. Browsers and other apps that follow the system proxy use the chain; the rest connect directly. The previous system proxy settings are restored when Flow stops or quits.

### Notes for Windows

- Closing the window keeps Flow running in the notification area. Left-click the tray icon to open the window. Right-click it for a panel with the current status and options to start, stop or quit. To quit on close instead, turn off **Keep running when closed** in **Settings**.
- While the window is closed, a notification appears when connecting fails and when the chain drops or recovers.
- A wide window shows the menu on the left and cards in two columns. A narrow window uses the same layout as the phone.
- Only one proxy app can use a virtual adapter at a time. Quit Clash Verge or similar apps before starting Flow.
- If port `7890` is taken, Flow picks another one. When the virtual adapter is off, the port in use is shown under **Virtual Adapter (TUN)** on the **Dashboard**.

## Hotspot Sharing

Available on Android only.

| | Auto | Manual |
|---|---|---|
| Setup on the phone | Pair once | None |
| Setup on each device | None | Set an HTTP proxy in Wi-Fi settings |
| Devices without a proxy set | Use the chain | Use the phone's direct connection |

In manual mode the proxy address is `flow.local:7890`, or the hotspot IP shown in the app.

### Pairing for Auto Mode

Android does not let regular apps route hotspot traffic. Flow uses the system's **Wireless debugging** to start a helper process with shell privileges. Each phone needs to be paired once:

1. Turn on **Phone Hotspot**, choose **Auto**, and complete the steps listed in the app.
2. In Developer options, turn on **Wireless debugging**, tap its text to open the details page, then tap **Pair device with pairing code**.
3. Keep that dialog open, pull down the notification shade, and enter the 6-digit code in the Flow notification.

Notes:

- Wireless debugging can only be turned on while connected to Wi-Fi. This is a system restriction. You can disconnect after pairing.
- After a reboot, the phone needs to connect to any Wi-Fi network once before the helper can start again.
- The helper relies on **USB debugging**, which stays on after pairing. You can turn it off when you are not using the hotspot.
- When the proxy is stopped, the hotspot is turned off first.

## Troubleshooting

<details>
<summary><b>"Proxy nodes work, but none can reach your static IP"</b></summary>

Check the static IP type, address, port, username, and password, and make sure it has not expired. Some providers restrict the source region; try a proxy node in another region.

</details>

<details>
<summary><b>The lowest-latency route is not being used</b></summary>

A node may be pinned. Open **Proxies** and tap **Auto lowest latency route** to switch back to automatic selection.

</details>

<details>
<summary><b>Android: the connection drops in the background</b></summary>

Some systems freeze background apps. Allow Flow to run in the background and enable its autostart permission in system settings.

</details>

<details>
<summary><b>Android: no notification for the pairing code</b></summary>

Make sure Flow is allowed to post notifications and the pairing dialog is still open. Closing the dialog invalidates the code, and a new one is needed.

</details>

<details>
<summary><b>Android: the hotspot could not route through the proxy</b></summary>

Some devices do not hand hotspot traffic to a test network, and auto mode cannot work on them. Flow turns the hotspot off so that traffic does not go out directly. Use manual mode instead.

</details>

<details>
<summary><b>Windows: another proxy app's virtual adapter is active</b></summary>

Two virtual adapters compete for the same traffic. Quit the other proxy app or turn off its TUN mode, then start Flow.

</details>

<details>
<summary><b>Windows: the virtual adapter did not start</b></summary>

Check the log at `%LOCALAPPDATA%\Flow\flow.log`. Security software blocking the adapter driver is a common cause.

</details>

## Building

### Android

The project does not use Gradle. `tools/Build.java` compiles, packages, and signs the app.

#### Prerequisites

- JDK 17 or later
- Android SDK with `build-tools` 34 or later and `platforms;android-34` or later. Set `ANDROID_HOME` or pass `--sdk` if it is not in the default location
- The Android arm64 APK of [FlClash](https://github.com/chen08209/FlClash/releases) 0.9.5, renamed to `base.apk` and placed in the project directory or its parent. Only `lib/arm64-v8a/libclash.so` is extracted from it
- A signing keystore named `flow.jks`, with the same password for the keystore and the key

SHA-256 of `base.apk`:

```text
a5b6d3a59f307c1689b96b757086c59ecd8f3addd99cbc707999db7fba08bd06
```

#### Packaging

```bash
# Generate a signing key (once)
keytool -genkeypair -keystore flow.jks -alias app -keyalg RSA -keysize 2048 -validity 10000

# macOS / Linux
KEY_PASS=your-password java tools/Build.java --public
```

```powershell
# Windows PowerShell
$env:KEY_PASS = "your-password"
java tools/Build.java --public
```

The APK is written to `build/Flow.apk`.

| Option | Description |
|---|---|
| `--public` | Leaves out the static IP from `private.properties` |
| `--debug` | Builds a debuggable APK |
| `--install` | Installs and opens the app through adb after building |
| `--base`, `--sdk`, `--platform`, `--key`, `--out` | Set the corresponding file or directory |
| `--aidl` | Regenerates the interface code after an `.aidl` change |

Builds signed with your own key cannot install official updates. Turn off **Auto check updates** in **Settings**, or change `REPO` in `Updater.java`.

### Windows

Requires [Go](https://go.dev/dl/) 1.27 or later, and [NSIS](https://nsis.sourceforge.io/) 3 for the installer.

```powershell
powershell -ExecutionPolicy Bypass -File windows\build.ps1
```

The program is written to `build/Flow.exe`, and `build/Flow-Setup-<version>.exe` is created if NSIS is installed. Use `sh windows/build.sh` to cross-compile on Linux or macOS.

## Project Layout

| Path | Description |
|---|---|
| `src/io/github/nixnaug/flow/ChainConfig.java` | Proxy chain, routing rules, and DNS |
| `src/io/github/nixnaug/flow/Pairing.java` | Route testing and selection |
| `src/io/github/nixnaug/flow/ProxyService.java` | VPN and foreground service |
| `src/io/github/nixnaug/flow/Share.java`, `HotspotShell.java` | Hotspot routing and control |
| `src/io/github/nixnaug/flow/Helper.java`, `adb/` | Pairing and starting the hotspot helper |
| `src/io/github/nixnaug/flow/Updater.java` | Update check and signature verification |
| `windows/` | Windows version: window, system proxy, proxy chain, and installer script |
| `assets/index.html` | User interface, shared by both platforms |
| `libs/core-iface.dex` | Java interface of `libclash.so` |
| `tools/Build.java` | Android build tool |
| `dev/` | Test scripts, see [dev/README.md](dev/README.md) (Chinese) |

## Privacy and Security

- Flow has no servers of its own and collects no data.
- Profiles and settings stay on the device: in the app's private storage on Android, excluded from system cloud backup, and in `%LOCALAPPDATA%\Flow` on Windows.
- The interface is bundled with the app and loads no external resources.
- On Windows, the interface is served on the local machine only, at an address containing a random token.
- The hotspot helper interface only accepts calls from shell (uid 2000) and root (uid 0).

Flow connects to the network only for the following:

| Purpose | Address |
|---|---|
| Updating subscriptions | The URLs you enter |
| Latency tests | `www.gstatic.com` |
| DNS | `1.1.1.1`, `8.8.8.8` through the chain; `223.5.5.5`, `1.1.1.1` for proxy node hostnames |
| Exit IP and location lookup | `api.ip.sb`, `ipwho.is`, `ipapi.co`, `ipinfo.io`, `api.ipify.org`, tried in order through the chain |
| Update check | GitHub; can be turned off |

The Windows log stays on the device and records the hostnames of failed connections. When opening an issue, remove subscription URLs and static IP credentials from logs and screenshots.

## License and Credits

Flow is released under [GPL-3.0](LICENSE).

| Project | License | Used for |
|---|---|---|
| [FlClash](https://github.com/chen08209/FlClash) 0.9.5 | GPL-3.0 | Proxy core `libclash.so` and its Java interface on Android, unmodified; the Windows version compiles in the same version of [mihomo](https://github.com/chen08209/Clash.Meta) |
| [jsQR](https://github.com/cozmo/jsQR) 1.4.0 | Apache-2.0 | QR code recognition, unmodified |
| [country-flag-icons](https://gitlab.com/catamphetamine/country-flag-icons) 1.6.22 | MIT | Flag icons |
| [go-webview2](https://github.com/jchv/go-webview2) | MIT | Window on Windows |
| [Wintun](https://www.wintun.net/) | See its license | Virtual adapter driver on Windows, bundled with mihomo |
| [prism_ui](https://github.com/chen08209/prism_ui) | GPL-3.0 | Navigation bar animation parameters |
| [Shizzi](https://github.com/carlelieser/shizzi) | MIT | Hotspot approach |
| [v2rayNG #5903](https://github.com/2dust/v2rayNG/pull/5903) | GPL-3.0 | Hotspot approach |

The wireless debugging pairing and connection protocols are implemented from AOSP adb and BoringSSL SPAKE2.

Comply with the laws and regulations that apply where you use it.
