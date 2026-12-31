<div align="center">

<img src="docs/icon.png" width="96" alt="Flow">

# Flow

A chain proxy client that links your proxy node to your own static IP

[![Release](https://img.shields.io/github/v/release/NIXNAUG/Flow)](https://github.com/NIXNAUG/Flow/releases/latest)
[![License](https://img.shields.io/badge/license-GPL--3.0-blue)](LICENSE)
![Android](https://img.shields.io/badge/Android-8.0%2B-3DDC84)
![Windows](https://img.shields.io/badge/Windows-10%2B-0078D4)
![macOS](https://img.shields.io/badge/macOS-13%2B-555555)

English | [中文](README_ZH.md)

</div>

> [!IMPORTANT]
> **Flow is only a client.** It does not provide proxy nodes, subscriptions, static IPs, or any network service, and the project runs no servers. You bring your own and are responsible for using them lawfully. See [Acceptable Use](AUP.md).

**[Download](#download-and-verify)** · [Quick start](#quick-start) · [Routing and limits](#routing-and-limits) · [Privacy](#privacy-and-network-activity) · [Troubleshooting](#troubleshooting) · [Building](#building-and-contributing)

## What Flow Is and Is Not

```text
Your device → Proxy node → Your static IP → Website
```

Whichever proxy node you use, websites see the address of your static IP.

It is for you if:

- You need an exit IP that does not change with the node
- You would rather lose access for a while than have traffic leave from another IP when the chain drops
- You want the same exit on your phone and computer

You need:

- A subscription, or your own proxy nodes
- A static IP that accepts SOCKS5 or HTTP proxy connections. This is optional; without one, the exit is the proxy node's IP

Flow is not:

- A VPN provider or a reseller. No node, subscription, or provider is built in or recommended
- An anonymity tool. Your static IP provider and the websites you sign in to can still identify you
- A way into a company network, or a guarantee that any particular site or service will be reachable

![macOS version, sample data](docs/mac.png)

<details>
<summary><b>More screenshots: Windows, Android (sample data)</b></summary>

![Windows version](docs/windows.png)

| Dashboard | Exit Selection | Config | Settings |
|---|---|---|---|
| ![Dashboard](docs/home.png) | ![Exit Selection](docs/nodes.png) | ![Config](docs/config.png) | ![Settings](docs/settings.png) |

</details>

## Download and Verify

[GitHub Releases](https://github.com/NIXNAUG/Flow/releases/latest) is the only official source. Files from anywhere else, such as file-sharing sites or chat groups, are not official.

| System | File | Requirements | Architecture |
|---|---|---|---|
| Android | `Flow-<version>.apk` | Android 8.0 or later | 64-bit ARM |
| Windows | `Flow-Setup-<version>.exe` | Windows 10 or later, administrator rights | x64 |
| macOS | `Flow-<version>.dmg` | macOS 13 or later | Apple silicon only |

Tested on Android 16 and 17, and on a beta of macOS 27.4. Other versions that meet the requirements have not been tested one by one.

### 1. Check the file

Calculate the SHA-256 of the file and compare it with the one shown next to the file on the release page, or in `SHA256SUMS`:

```powershell
# Windows PowerShell
Get-FileHash .\Flow-Setup-<version>.exe
```

```bash
# macOS or Linux
shasum -a 256 Flow-<version>.dmg
```

If they differ, delete the file and download it again. A match means the file is the one published here; it is not a substitute for a code signature.

The APK is signed. From 26.4.1, releases use the certificate below, which you can check with `apksigner verify --print-certs`:

```text
SHA-256: 5a8fd338122de2bec04cbaf8a814915693cb7901028f1de06841b4c668324430
```

Versions 26.1 to 26.4 were signed with an earlier key (`14bdaf8a…36a4a1`) that is no longer in use. To move from one of them to 26.4.1 or later, write down your subscription URLs and static IP, uninstall the old version, then install the new one.

The Windows and macOS packages are **not** signed with a paid certificate, and the macOS package is not notarized. The system therefore warns you the first time. Continue only after the SHA-256 matches. You can also [build Flow yourself](docs/building.md) and [compare the result](docs/building.md#reproducible-builds).

### 2. Install

- **Android**: Open the APK. When asked, allow your browser or file manager to install apps.
- **Windows**: Run the installer. If "Windows protected your PC" appears and the SHA-256 matches, click **More info**, then **Run anyway**. Flow asks for administrator rights each time it opens, because creating the virtual adapter needs them.
- **macOS**: Open the disk image, drag Flow to **Applications**, and open it from there. If macOS blocks it and the SHA-256 matches, open **System Settings** → **Privacy & Security** and click **Open Anyway**. Then enter your password to install the background service that creates the virtual adapter. You are asked again after an update, but not after a restart.

## Quick Start

Flow starts empty: no nodes are included.

1. Quit other VPN and proxy apps.
2. Open **Config** and add your subscription or node under **Proxies**.
3. Enter your exit under **Static IP**, or leave it empty.
4. Go back to **Dashboard** and tap the start button. On Android, allow the VPN connection the first time.
5. Check that the exit IP on the dashboard is your static IP.

If no route works, Flow does not connect and tells you whether the proxy nodes or the static IP is the problem.

The static IP can be typed in, scanned, or pasted in any of these formats:

```text
203.0.113.10:1080:username:password
username:password@203.0.113.10:1080
socks5://username:password@203.0.113.10:1080
https://username:password@203.0.113.10:443
```

Node links such as `ss://`, `vmess://`, `vless://`, and `trojan://` also work as the exit.

<details>
<summary><b>Supported protocols</b></summary>

Shadowsocks, ShadowsocksR, VMess, VLESS, Trojan, Hysteria, Hysteria2, TUIC, AnyTLS, SOCKS5, HTTP / HTTPS, Snell, WireGuard, Mieru, SSH.

</details>

## Routing and Limits

With a static IP set and the virtual adapter on:

| Traffic | What happens |
|---|---|
| LAN addresses, `.local`, `.lan` | Direct |
| Everything else | Proxy node → static IP |
| DNS queries | DNS over HTTPS through the chain (`1.1.1.1`, `8.8.8.8`) |
| QUIC (UDP 443) | Rejected; browsers switch to TCP |
| Other UDP | Through the chain; rejected if the static IP does not support UDP |
| IPv6 | Taken over by the virtual adapter, so it does not go around the chain |
| Connections that bypass the virtual adapter | Cut off; they reconnect through the chain |
| Anything while the chain is down | Blocked until the chain recovers |

### Fail closed: what it covers

When the chain drops, Flow blocks traffic. It does not switch to the node's IP or to a direct connection.

It covers only traffic that enters Flow while Flow is running. It does **not** cover:

- **Flow stopped, quit, or closed unexpectedly.** The device goes back to a direct connection. On macOS, if the background service closes unexpectedly while the virtual adapter is on, traffic stays blocked until the service restarts by itself and reconnects. On Android you can turn on **Always-on VPN** and **Block connections without VPN** for Flow in the system settings; the phone then has no network while Flow is stopped.
- **The virtual adapter turned off.** Apps that do not use the proxy connect directly.
- **LAN traffic**, which is always direct.

The message can come later than the block. While apps are using the network, **Disconnected** usually appears within about 20 seconds. When nothing is using the network, it appears at the next re-test, which can take a few minutes; macOS checks about every 30 seconds.

If a new subscription or setting is invalid, Flow keeps using the previous one and shows a message.

### Virtual adapter

It is **on** by default. If you turn it off on the dashboard:

| System | Goes through the chain | Everything else |
|---|---|---|
| Android | Apps whose proxy is set to `127.0.0.1:7890` (HTTP or SOCKS5) | Uses the phone's own network |
| Windows, macOS | Apps that follow the system proxy, such as most browsers | Connects directly |

The original system proxy settings are restored when you stop or quit. Flow's port listens on `127.0.0.1` only and has no password, so other programs on the same device can use it.

### Automatic route selection

- Each proxy node is tested together with the static IP. On connecting, Flow uses the fastest route found.
- While connected, all routes are re-tested about every 5 minutes; on Android only while the screen is on.
- Flow switches only when another route is at least 50 ms faster, or when the current one fails. A route that is slow but still works is not treated as down.
- To always use one node, pin it on the **Proxies** page. If it fails, Flow blocks traffic instead of switching.

### Hotspot sharing (Android only)

Devices on the phone's hotspot can use the chain, without root. It is **off** by default. Anyone on your hotspot then uses your static IP, so set a strong hotspot password. Auto mode also needs wireless debugging. See [Hotspot Sharing](docs/hotspot.md).

## Privacy and Network Activity

**No telemetry, and no servers of our own.** Flow does connect to third parties, listed here in full:

| Purpose | Address | Through the chain | What the other side sees |
|---|---|---|---|
| Adding or refreshing a subscription | The URL you enter | Direct first, then the chain if that fails. On Windows and macOS, through the chain while connected with the virtual adapter on | Your **real IP** when direct, and the subscription URL |
| Latency tests | `www.gstatic.com` | Yes. If every route fails, nodes are also tested without the static IP | The static IP, or the node's IP |
| DNS | `1.1.1.1`, `8.8.8.8` | Yes | The static IP and the hostnames looked up |
| Resolving proxy node hostnames | `223.5.5.5`, `1.1.1.1` | **No** | Your **real IP** and the hostnames of your nodes |
| Resolving LAN hostnames | System DNS, `223.5.5.5` | **No** | Your **real IP** and the hostnames looked up |
| Exit IP lookup | `api.ip.sb`, `ipwho.is`, `ipapi.co`, `ipinfo.io`, `api.ipify.org`, in order until one answers | Yes | The static IP |
| Update check, can be turned off | GitHub | Yes while connected, direct if that fails or when not connected | The static IP, or your **real IP** when direct |

Without a static IP, read "static IP" in this table as the proxy node's IP. Your proxy node's provider always sees your real IP.

Subscriptions, nodes, and credentials stay on the device. So do the log, which on Windows and macOS includes the hostnames of failed connections, and a cache of hostnames you have visited. [Privacy](PRIVACY.md) explains where they are and how to delete them.

## Platform Notes

**Android**

- Some systems freeze apps in the background. Allow Flow to run in the background and to start automatically.
- If Flow was running when the phone was turned off, it reconnects after a restart.

**Windows**

- Closing the window leaves Flow running in the notification area. Right-click the icon to stop or quit. You can turn this off in **Settings**.
- If port `7890` is in use, Flow picks another. The dashboard shows it when the virtual adapter is off.
- While connected with the virtual adapter on, Flow uses the built-in Windows Filtering Platform (WFP) to block connections that bypass the adapter. Connections opened earlier are cut and reconnect through the chain. Apps that insist on the physical adapter, such as other VPNs and some remote desktop or virtual machine software, may have no network until you stop Flow. Windows removes the rules when Flow stops or closes, and your Windows Firewall settings are not changed.

**macOS**

- Closing the window leaves Flow running in the menu bar. Click the icon to open, stop, or quit.
- The proxy runs in the background service, so it keeps running if the window closes unexpectedly.
- While connected with the virtual adapter on, Flow uses the built-in firewall (`pf`) to block connections that bypass the adapter. Connections opened earlier are cut and reconnect through the chain. Apps that insist on the physical adapter, such as other VPNs and some remote desktop or virtual machine software, may have no network until you stop Flow. The rules are removed when you stop, and `/etc/pf.conf` is not changed.
- To uninstall, click **Remove background service** in **Settings**, then move Flow to the Trash. Your subscriptions and static IP stay in `/Library/Application Support/Flow` until you delete that folder.

## Troubleshooting

> [!CAUTION]
> Before sharing a screenshot or log, remove subscription URLs, static IP addresses, usernames, and passwords.

<details>
<summary><b>"Disconnected" keeps appearing</b></summary>

**Cause**: The network, the proxy node, or the static IP is unstable. The message says which one failed.

**Fix**: If you pinned a node, pick another or go back to automatic. If the static IP cannot be reached, check that it has not expired and ask the provider about connection limits. If no node works, stop Flow, check that the network works, then refresh the subscription.

</details>

<details>
<summary><b>"Proxy nodes work, but none can reach your static IP"</b></summary>

**Cause**: The static IP details are wrong, it has expired, or the provider restricts where connections come from.

**Fix**: Check the type, address, port, username, and password. Then try a node in another region.

</details>

<details>
<summary><b>The lowest-latency route is not being used</b></summary>

**Cause**: A node is pinned, or the difference is under 50 ms, in which case Flow stays on the current route.

**Fix**: If a node is pinned, open **Proxies** and tap **Auto lowest latency route**.

</details>

<details>
<summary><b>Company or school internal sites do not open</b></summary>

**Cause**: Internal names are usually known only to the internal DNS, and Flow's DNS queries go through the chain.

**Fix**: Use the internal IP, such as `10.x` or `192.168.x`, which connects directly. If you need the name, stop Flow first. Flow does not replace a company VPN.

</details>

<details>
<summary><b>Hotel or airport Wi-Fi does not work</b></summary>

**Cause**: These networks need you to sign in on a web page first.

**Fix**: Stop Flow, sign in, then start it again.

</details>

<details>
<summary><b>Some nodes from the subscription are missing</b></summary>

**Cause**: Entries whose names contain words such as "Traffic", "Expire", "Reset", or "Website" are treated as notices, not nodes. Names reserved by the proxy core, such as `DIRECT`, `REJECT`, and `GLOBAL`, are also hidden.

**Fix**: If one of them is a real node, add it manually under another name.

</details>

<details>
<summary><b>Android: disconnects in the background, or the hotspot does not work</b></summary>

For background disconnects, see [Platform Notes](#platform-notes). For the hotspot, see [Hotspot Sharing](docs/hotspot.md#troubleshooting).

</details>

<details>
<summary><b>Windows: another proxy app's virtual adapter is active, or the adapter did not turn on</b></summary>

**Cause**: Two virtual adapters compete for traffic, or security software blocked the adapter driver.

**Fix**: Quit the other proxy app or turn off its TUN mode, then start Flow. If it still fails, look at the log: `%LOCALAPPDATA%\Flow\flow.log`.

</details>

## Building and Contributing

- [Building and Project Layout](docs/building.md): prerequisites, commands, tests, and reproducible builds
- [Contributing](CONTRIBUTING.md): reporting problems and pull requests
- [Security](SECURITY.md): report vulnerabilities privately, not in a public issue

## License and Credits

Flow is released under [GPL-3.0](LICENSE). The source of each release is its tag in this repository.

| Component | Version | License | Used for |
|---|---|---|---|
| [mihomo, FlClash fork](https://github.com/chen08209/Clash.Meta/tree/fea29264f541cba170bb8b7dda84697aa1dbcc3b) | commit `fea29264f541` | GPL-3.0 | Proxy core. Compiled from source on Windows and macOS |
| [FlClash](https://github.com/chen08209/FlClash/tree/v0.9.5) | 0.9.5 | GPL-3.0 | On Android, its prebuilt core `libclash.so` and Java interface, unmodified. FlClash 0.9.5 uses the mihomo commit above |
| [Wintun](https://www.wintun.net/) | Bundled with sing-tun 0.4.29 | [Prebuilt binaries license](third/wintun/LICENSE) | Virtual adapter driver on Windows |
| [jsQR](https://github.com/cozmo/jsQR) | 1.4.0 | [Apache-2.0](third/jsqr/LICENSE) | QR code recognition, unmodified |
| [country-flag-icons](https://gitlab.com/catamphetamine/country-flag-icons) | 1.6.22 | [MIT](third/country-flag-icons/LICENSE) | Flag icons |
| [go-webview2](https://github.com/jchv/go-webview2) | See [go.mod](go.mod) | MIT | Window on Windows |

[THIRD_PARTY.txt](assets/THIRD_PARTY.txt) lists every bundled component with its version and full license text. It is also in the app under **Settings** → **Third-party licenses**.

Also drawn on: navigation bar animation parameters from [prism_ui](https://github.com/chen08209/prism_ui) (GPL-3.0); the hotspot approach of [Shizzi](https://github.com/carlelieser/shizzi) (MIT) and [v2rayNG #5903](https://github.com/2dust/v2rayNG/pull/5903) (GPL-3.0); and the wireless debugging protocols of AOSP adb and BoringSSL SPAKE2.

Flow is an independent project. It is not affiliated with or endorsed by the projects and companies named here, and their names and trademarks belong to their owners.

## Compliance

Follow the laws that apply where you are and the terms of the services you use. Unlawful use and abuse are not allowed; see [Acceptable Use](AUP.md).
