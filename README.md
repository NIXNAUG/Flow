<div align="center">

<img src="docs/icon.png" width="96" alt="Flow">

# Flow

Chain proxy client with a fixed static IP exit, for Android, Windows, and macOS

[![Release](https://img.shields.io/github/v/release/NIXNAUG/Flow)](https://github.com/NIXNAUG/Flow/releases/latest)
[![License](https://img.shields.io/badge/license-GPL--3.0-blue)](LICENSE)
![Android](https://img.shields.io/badge/Android-8.0%2B-3DDC84)
![Windows](https://img.shields.io/badge/Windows-10%2B-0078D4)
![macOS](https://img.shields.io/badge/macOS-13%2B-555555)

English | [中文](README_ZH.md)

</div>

Flow links your proxy nodes and your own static IP into one chain. Whichever node you use, websites see the same IP:

```text
Your device → Proxy node → Your static IP → Website
```

It is for you if:

- You need a fixed exit IP that does not change with the node
- You would rather lose access for a moment than have traffic leave from another IP when the chain drops
- You want the same exit on your phone and computer

Flow is only a client. **It does not provide nodes or static IPs.** You need:

- A proxy subscription, or your own proxy nodes
- A static IP (SOCKS5 or HTTP proxy). Flow also works without one; the exit is then the proxy node's IP

![macOS version](docs/mac.png)

<details>
<summary><b>More screenshots: Windows, Android</b></summary>

![Windows version](docs/windows.png)

| Dashboard | Exit Selection | Config | Settings |
|---|---|---|---|
| ![Dashboard](docs/home.png) | ![Exit Selection](docs/nodes.png) | ![Config](docs/config.png) | ![Settings](docs/settings.png) |

</details>

**Contents**: [Features](#features) · [Download and Install](#download-and-install) · [Getting Started](#getting-started) · [How Traffic Is Routed](#how-traffic-is-routed) · [Troubleshooting](#troubleshooting) · [Privacy](#privacy) · [Building](#building) · [Feedback and Contributing](#feedback-and-contributing)

## Features

- **Fixed exit**: Switching nodes does not change your IP. Fill in the static IP field by field, paste a full string, or scan a QR code.
- **Automatic route selection**: Each proxy node is tested together with the static IP. The lowest-latency route is used by default, or you can pin one. Routes are re-tested about every 5 minutes while connected; on Android only while the screen is on.
- **Fail closed**: If the chain drops, traffic is blocked until it recovers. It does not fall back to the node's IP or a direct connection.
- **Covers every app**: The virtual adapter is on by default, so all apps on the device use the chain without separate setup.
- **Import options**: Subscription URLs, proxy URIs, QR codes, local files, and manual entry. Multiple profiles can be saved.
- **Hotspot sharing (Android)**: Devices connected to the phone's hotspot can use the chain, without root. See [Hotspot Sharing](docs/hotspot.md).
- **Exit information**: Country, location, ISP, ASN, and time zone of the exit IP.
- **Interface**: English and Chinese, light and dark. Follows the system by default. The same interface on all three platforms.

Supported protocols: Shadowsocks, ShadowsocksR, VMess, VLESS, Trojan, Hysteria, Hysteria2, TUIC, AnyTLS, SOCKS5, HTTP / HTTPS, Snell, WireGuard, Mieru, SSH.

## Download and Install

Get the latest version from [Releases](https://github.com/NIXNAUG/Flow/releases/latest).

| System | File | Requirements |
|---|---|---|
| Android | `Flow-<version>.apk` | Android 8.0 or later, 64-bit ARM |
| Windows | `Flow-Setup-<version>.exe` | Windows 10 or later, 64-bit (x64), administrator rights |
| macOS | `Flow-<version>.dmg` | macOS 13 or later, Apple silicon (Intel is not supported) |

The Windows and macOS packages do not have a paid code signature, so the system blocks them the first time. Make sure the file came from this repository, then follow the steps below.

### Android

Open the APK to install it. When asked, allow your browser or file manager to install apps. Tested on Android 16 and 17.

### Windows

1. Run the installer. If you see "Windows protected your PC", click **More info**, then **Run anyway**.
2. Windows asks for administrator rights each time Flow opens, because creating the virtual adapter requires them.

### macOS

1. Open the DMG, drag Flow to **Applications**, and open it from there.
2. If macOS blocks it, open **System Settings → Privacy & Security** and click **Open Anyway** at the bottom.
3. Enter your password to install the background service that creates the virtual adapter. You do not need to enter it when opening Flow or restarting later, only after an update.

Tested on macOS 27.

## Getting Started

1. Quit other VPN and proxy apps.
2. Open **Config** and add a subscription or node under **Proxies**.
3. Enter the exit under **Static IP**, or leave it empty.
4. Return to **Dashboard** and tap the start button. On Android, allow the VPN connection the first time.

Once connected, the dashboard shows the exit IP and its location. Check that it is your static IP. If no route works, Flow does not connect and tells you whether the proxy nodes or the static IP is at fault.

The static IP can be pasted in any of these forms:

```text
IP:port:user:password
user:password@IP:port
socks5://user:password@IP:port
https://user:password@IP:port
```

Proxy URIs such as `ss://`, `vmess://`, `vless://`, and `trojan://` also work as the exit.

## How Traffic Is Routed

```mermaid
flowchart LR
    A[Local apps] -->|Virtual adapter| C[Flow]
    B[Hotspot devices<br>Android only] --> C
    C --> D[Proxy node]
    D --> E[Static IP]
    E --> F[Website]
```

With a static IP set:

| Traffic | Handling |
|---|---|
| LAN addresses, `.local`, `.lan` | Direct |
| All other destinations | Proxy node → Static IP |
| DNS queries | DoH through the chain (`1.1.1.1`, `8.8.8.8`) |
| QUIC (UDP 443) | Rejected; browsers fall back to TCP |
| UDP not supported by the static IP | Rejected |
| Any traffic while the chain is down | Rejected until the chain recovers |

### What Fail Closed Covers

- Only traffic that enters Flow. With the virtual adapter off, apps that do not use the proxy connect directly.
- When Flow is stopped, quits, or closes unexpectedly, the device goes back to its direct connection. On macOS, if the background service exits unexpectedly, it restarts by itself and blocks traffic before reconnecting, with a brief gap before the restart. On Android, you can turn on **Always-on VPN** and **Block connections without VPN** for Flow in the system's VPN settings. The phone then has no internet access while Flow is stopped.
- While apps are using the network, **Disconnected** usually appears within 15 seconds after the chain drops. When nothing is using the network, it appears at the next re-test, which may take a few minutes; the macOS version checks about every 30 seconds. Traffic is blocked from the moment it drops.
- If a new subscription or setting is invalid, Flow keeps using the previous configuration and shows a message. It does not disconnect.

### Turning Off the Virtual Adapter

The virtual adapter is on by default, and every app on the device uses the chain. When it is turned off on the **Dashboard**:

- **Android**: Only apps whose proxy is set to `127.0.0.1:7890` (HTTP or SOCKS5) use the chain. Other apps use the phone's own connection. Hotspot sharing is not affected.
- **Windows and macOS**: Flow uses the system proxy instead. Browsers and other apps that follow the system proxy use the chain; the rest connect directly. The previous system proxy settings are restored when Flow stops or quits.

## Notes for Windows

- Closing the window keeps Flow running in the notification area. Left-click the icon to open the window; right-click it to see the status, start, stop, or quit. To quit on close instead, turn off **Keep running when closed** in **Settings**.
- Only one proxy app can use a virtual adapter at a time. Quit Clash Verge or similar apps before starting Flow.
- If port `7890` is taken, Flow uses another one. When the virtual adapter is off, the port in use is shown under **Virtual Adapter (TUN)** on the **Dashboard**.

## Notes for macOS

- Closing the window keeps Flow running in the menu bar, still connected. Use the menu bar icon to open, stop, or quit.
- The proxy runs in a background service. If the window exits unexpectedly, the proxy is not affected. If the service exits unexpectedly, it restarts by itself, blocks traffic first, and then reconnects.
- Quit other VPN and proxy apps before starting Flow.
- To uninstall, click **Remove background service** in **Settings**, then move Flow to the Trash. Your profiles and static IP stay in `/Library/Application Support/Flow`.

## Troubleshooting

<details>
<summary><b>Company or school internal sites do not open while Flow is on</b></summary>

Internal hostnames are usually known only to the internal DNS server, while Flow sends DNS queries through the chain, so they cannot be resolved. Private IP addresses such as `10.x` and `192.168.x` still open directly. If a site is only reachable by name, stop Flow first.

Flow only changes the exit IP. It does not replace a company VPN for reaching an internal network.

</details>

<details>
<summary><b>Hotel or airport Wi-Fi does not work after connecting</b></summary>

These networks usually require signing in on a web page first. Stop Flow, sign in, then start it again.

</details>

<details>
<summary><b>"Proxy nodes work, but none can reach your static IP"</b></summary>

Check the static IP type, address, port, username, and password, and make sure it has not expired. Some providers restrict the source region; try a proxy node in another region.

</details>

<details>
<summary><b>The lowest-latency route is not being used</b></summary>

A node may be pinned. Open **Proxies** and tap **Auto lowest latency route** to go back to automatic selection.

</details>

<details>
<summary><b>Some nodes from my subscription are missing</b></summary>

Nodes with words such as "Traffic", "Expire", "Reset", or "Website" in their names are treated as provider notices and are not listed. Nodes named after reserved names of the proxy core, such as `DIRECT`, `REJECT`, or `GLOBAL`, are not listed either.

</details>

<details>
<summary><b>Android: the connection drops in the background</b></summary>

Some systems freeze background apps. Allow Flow to run in the background and enable its autostart permission in system settings.

</details>

<details>
<summary><b>Android: no pairing notification, or the hotspot could not route through the proxy</b></summary>

See [Hotspot Sharing](docs/hotspot.md#troubleshooting).

</details>

<details>
<summary><b>Windows: another proxy app's virtual adapter is active</b></summary>

Two virtual adapters compete for the same traffic. Quit the other proxy app or turn off its TUN mode, then start Flow.

</details>

<details>
<summary><b>Windows: the virtual adapter did not start</b></summary>

Check the log at `%LOCALAPPDATA%\Flow\flow.log`. Security software blocking the adapter driver is a common cause.

</details>

## Privacy

Flow has no servers of its own and collects no data. Subscriptions, nodes, and the static IP stay on the device: in the app's private storage on Android, excluded from system backup, in `%LOCALAPPDATA%\Flow` on Windows, and in `/Library/Application Support/Flow` on macOS, readable by administrators only.

Besides forwarding your traffic, Flow connects to the network only for the following:

| Purpose | Address | Through the chain |
|---|---|---|
| Updating subscriptions | The URLs you enter | Direct first, then through the chain if that fails. The subscription provider sees your real IP. On Windows and macOS, it goes through the chain while connected with the virtual adapter on |
| Latency tests | `www.gstatic.com` | Yes. When every route fails, proxy nodes are also tested without the static IP to find out which side is at fault |
| DNS | `1.1.1.1`, `8.8.8.8` | Yes |
| Resolving proxy node and LAN hostnames | `223.5.5.5`, `1.1.1.1`, system DNS | No |
| Exit IP lookup | `api.ip.sb`, `ipwho.is`, `ipapi.co`, `ipinfo.io`, `api.ipify.org`, tried in order | Yes |
| Update check | GitHub; can be turned off | Yes while connected, direct if that fails |

The Windows and macOS logs stay on the device and record the hostnames of failed connections.

## Building

See [Building and Project Layout](docs/building.md).

## Feedback and Contributing

Report problems and suggestions in [Issues](https://github.com/NIXNAUG/Flow/issues), with your system version, Flow version, and the steps to reproduce. **Remove subscription URLs and static IP credentials from screenshots and logs first.**

Pull requests are welcome. All three platforms share one interface, so keep each of them in mind when changing `assets/index.html`. After changing `windows/`, run the [tests](docs/building.md#windows).

## License and Credits

Flow is released under [GPL-3.0](LICENSE). The proxy core is [mihomo](https://github.com/MetaCubeX/mihomo), taken from FlClash 0.9.5.

| Project | License | Used for |
|---|---|---|
| [FlClash](https://github.com/chen08209/FlClash) 0.9.5 | GPL-3.0 | Proxy core `libclash.so` and its Java interface on Android, unmodified; the Windows and macOS versions compile in the same version of [mihomo](https://github.com/chen08209/Clash.Meta) |
| [jsQR](https://github.com/cozmo/jsQR) 1.4.0 | Apache-2.0 | QR code recognition, unmodified |
| [country-flag-icons](https://gitlab.com/catamphetamine/country-flag-icons) 1.6.22 | MIT | Flag icons |
| [go-webview2](https://github.com/jchv/go-webview2) | MIT | Window on Windows |
| [Wintun](https://www.wintun.net/) | See its license | Virtual adapter driver on Windows, bundled with mihomo |
| [prism_ui](https://github.com/chen08209/prism_ui) | GPL-3.0 | Navigation bar animation parameters |
| [Shizzi](https://github.com/carlelieser/shizzi) | MIT | Hotspot approach |
| [v2rayNG #5903](https://github.com/2dust/v2rayNG/pull/5903) | GPL-3.0 | Hotspot approach |

The full license texts of the bundled components are in [THIRD_PARTY.txt](assets/THIRD_PARTY.txt), also available in the app under **Settings** → **Third-party licenses**.

The wireless debugging pairing and connection protocols are implemented from AOSP adb and BoringSSL SPAKE2.

Comply with the laws and regulations that apply where you use it.
