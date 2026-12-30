<div align="center">

<img src="docs/icon.png" width="96" alt="Flow">

# Flow

Chain proxy client for Android with a fixed static IP exit and hotspot sharing. No root required.

[![Release](https://img.shields.io/github/v/release/NIXNAUG/Flow)](https://github.com/NIXNAUG/Flow/releases/latest)
[![License](https://img.shields.io/badge/license-GPL--3.0-blue)](LICENSE)
![Platform](https://img.shields.io/badge/Android-8.0%2B-3DDC84)
![ABI](https://img.shields.io/badge/ABI-arm64--v8a-lightgrey)

English | [中文](README_ZH.md)

</div>

## Overview

Flow links your proxy nodes and your own static IP into one chain. Traffic enters through a proxy node and leaves from the static IP, so the destination always sees the static IP. If no static IP is set, traffic leaves directly from the proxy node.

The chain is available to the phone itself and to devices connected to its hotspot. The proxy core is [mihomo](https://github.com/MetaCubeX/mihomo), taken from FlClash 0.9.5.

| Dashboard | Exit Selection | Config | Settings |
|---|---|---|---|
| ![Dashboard](docs/home.png) | ![Exit Selection](docs/nodes.png) | ![Config](docs/config.png) | ![Settings](docs/settings.png) |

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
| Hotspot sharing | Auto mode needs no setup on connected devices; manual mode uses an HTTP proxy |
| Virtual adapter | Covers all apps by default. Can be turned off to set the proxy per app |
| Interface | Light and dark, English and Chinese. Follows the system by default |
| In-app updates | Fetched from GitHub Releases, with a signature check before installation. Can be turned off |

**Supported protocols:** Shadowsocks, ShadowsocksR, VMess, VLESS, Trojan, Hysteria, Hysteria2, TUIC, AnyTLS, SOCKS5, HTTP / HTTPS, Snell, WireGuard, Mieru, SSH

## How It Works

```mermaid
flowchart LR
    A[Phone apps] -->|Virtual adapter| C[Flow<br>mihomo core]
    B[Hotspot devices] -->|Hotspot TUN| C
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

These rules apply to traffic that enters Flow. When Flow is stopped, the phone goes back to its direct connection.

## Requirements

| Item | Requirement |
|---|---|
| CPU | 64-bit ARM (`arm64-v8a`) |
| System | Android 8.0 or later |
| Auto hotspot | Generally Android 13 or later; availability depends on the device |

Tested on Android 16 and Android 17. Auto hotspot has so far been tested on Android 17 only.

## Installation

Download the latest `.apk` from [Releases](https://github.com/NIXNAUG/Flow/releases/latest) and install it.

## Usage

1. Open **Config** and add a subscription or node under **Proxies**.
2. Enter the exit under **Static IP**. Leave it empty if you do not have one.
3. Return to **Dashboard**, tap the start button, and allow the VPN connection.

The dashboard shows the current exit IP once connected. If no route works, Flow does not connect and reports whether the proxy nodes or the static IP is at fault.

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

The virtual adapter is on by default. When it is turned off in **Settings**, only apps whose proxy is set to `127.0.0.1:7890` (HTTP or SOCKS5) use the chain. Other apps use the phone's direct connection. Hotspot sharing is not affected.

## Hotspot Sharing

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

Check the label after the node name on the dashboard. **(Pinned)** means a node has been fixed. Open **Proxies** and tap **Auto lowest latency route** to switch back.

</details>

<details>
<summary><b>The connection drops in the background</b></summary>

Some systems freeze background apps. Allow Flow to run in the background and enable its autostart permission in system settings.

</details>

<details>
<summary><b>No notification for the pairing code</b></summary>

Make sure Flow is allowed to post notifications and the pairing dialog is still open. Closing the dialog invalidates the code, and a new one is needed.

</details>

<details>
<summary><b>The hotspot could not route through the proxy</b></summary>

Some devices do not hand hotspot traffic to a test network, and auto mode cannot work on them. Flow turns the hotspot off so that traffic does not go out directly. Use manual mode instead.

</details>

## Building

The project does not use Gradle. `tools/Build.java` compiles, packages, and signs the app.

### Prerequisites

- JDK 17 or later
- Android SDK with `build-tools` 34 or later and `platforms;android-34` or later. Set `ANDROID_HOME` or pass `--sdk` if it is not in the default location
- The Android arm64 APK of [FlClash](https://github.com/chen08209/FlClash/releases) 0.9.5, renamed to `base.apk` and placed in the project directory or its parent. Only `lib/arm64-v8a/libclash.so` is extracted from it
- A signing keystore named `flow.jks`, with the same password for the keystore and the key

SHA-256 of `base.apk`:

```text
a5b6d3a59f307c1689b96b757086c59ecd8f3addd99cbc707999db7fba08bd06
```

### Packaging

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

## Project Layout

| Path | Description |
|---|---|
| `src/io/github/nixnaug/flow/ChainConfig.java` | Proxy chain, routing rules, and DNS |
| `src/io/github/nixnaug/flow/Pairing.java` | Route testing and selection |
| `src/io/github/nixnaug/flow/ProxyService.java` | VPN and foreground service |
| `src/io/github/nixnaug/flow/Share.java`, `HotspotShell.java` | Hotspot routing and control |
| `src/io/github/nixnaug/flow/Helper.java`, `adb/` | Pairing and starting the hotspot helper |
| `src/io/github/nixnaug/flow/Updater.java` | Update check and signature verification |
| `assets/index.html` | User interface |
| `libs/core-iface.dex` | Java interface of `libclash.so` |
| `tools/Build.java` | Build tool |
| `dev/` | Test scripts, see [dev/README.md](dev/README.md) (Chinese) |

## Privacy and Security

- Flow has no servers of its own and collects no data.
- Profiles and settings are kept in the app's private storage and excluded from system cloud backup.
- The interface is bundled with the app and loads no external resources.
- The hotspot helper interface only accepts calls from shell (uid 2000) and root (uid 0).

Flow connects to the network only for the following:

| Purpose | Address |
|---|---|
| Updating subscriptions | The URLs you enter |
| Latency tests | `www.gstatic.com` |
| DNS | `1.1.1.1`, `8.8.8.8` through the chain; `223.5.5.5`, `1.1.1.1` for proxy node hostnames |
| Exit IP lookup | `api.ipify.org`, `ipinfo.io`, `ifconfig.me` |
| Update check | GitHub; can be turned off |

When opening an issue, remove subscription URLs and static IP credentials from logs and screenshots.

## License and Credits

Flow is released under [GPL-3.0](LICENSE).

| Project | License | Used for |
|---|---|---|
| [FlClash](https://github.com/chen08209/FlClash) 0.9.5 | GPL-3.0 | Proxy core `libclash.so` and its Java interface, unmodified |
| [jsQR](https://github.com/cozmo/jsQR) 1.4.0 | Apache-2.0 | QR code recognition, unmodified |
| [prism_ui](https://github.com/chen08209/prism_ui) | GPL-3.0 | Navigation bar animation parameters |
| [Shizzi](https://github.com/carlelieser/shizzi) | MIT | Hotspot approach |
| [v2rayNG #5903](https://github.com/2dust/v2rayNG/pull/5903) | GPL-3.0 | Hotspot approach |

The wireless debugging pairing and connection protocols are implemented from AOSP adb and BoringSSL SPAKE2.

Comply with the laws and regulations that apply where you use it.
