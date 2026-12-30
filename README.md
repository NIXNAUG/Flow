# Flow

English | [中文](README_ZH.md)

An Android chain proxy app. Traffic goes through your proxy nodes first and exits through your own static IP; if no static IP is set, traffic exits directly through the proxy nodes.

Works for both the phone itself and devices connected to the phone's hotspot. No root required.

| Dashboard | Exit Selection | Config |
|---|---|---|
| ![Dashboard](docs/home.png) | ![Exit Selection](docs/nodes.png) | ![Config](docs/config.png) |

## Features

- **Proxy chain**: Phone → Proxy node → Static IP → Destination. Each node is benchmarked together with your static IP to measure end-to-end latency. Picks the lowest-latency route automatically, or lets you pin a specific node.
- **No traffic leaks**: When a static IP is configured, all traffic routes through it with no split-tunneling bypasses — only LAN traffic goes direct, and DNS queries are resolved over encrypted DNS through the proxy. If the chain drops, traffic is blocked instead of falling back to the node IP or direct connection.
- **Static IP**: Supports SOCKS5 (with optional TLS), HTTP, HTTPS, or any proxy URI. Paste a full string (such as `IP:port:user:pass`), scan a QR code, or fill in fields manually.
- **Proxy profiles**: Supports subscription URLs, proxy URIs, QR codes, local config files, and manual single-node entry. Save multiple profiles and switch with a tap.
- **Hotspot sharing (optional)**:
  - **Auto**: Connected devices route through the proxy with no client configuration. Requires a one-time pairing on the phone. Turning off the proxy shuts down the hotspot first to prevent leaks.
  - **Manual**: No pairing needed. Configure an HTTP proxy (`flow.local:7890` or the hotspot IP) in Wi-Fi settings on each client device. Devices without the proxy configured will use the phone's direct network.
- **Bilingual UI**: Automatically switches between English and Chinese based on your phone's system language.
- **In-app updates**: Checks GitHub Releases on launch and prompts before downloading. Can be disabled in settings.

Supported protocols: Shadowsocks, ShadowsocksR, VMess, VLESS, Trojan, Hysteria, Hysteria2, TUIC, AnyTLS, SOCKS5, HTTP / HTTPS, Snell, WireGuard, SSH.

## Installation & Requirements

Download the latest `.apk` from [Releases](https://github.com/NIXNAUG/Flow/releases/latest).

- 64-bit ARM (`arm64-v8a`), Android 8.0+
- Auto hotspot sharing generally requires Android 13+

Tested on Android 16 and Android 17. Auto hotspot sharing has so far only been tested on Android 17.

## Usage

1. Open **Config** and add a proxy profile by scanning a QR code, pasting a link, importing a file, or adding a node manually.
2. Enter your static IP under **Static IP**, or leave it blank to exit directly from proxy nodes.
3. Go back to **Dashboard**, tap Start, and grant VPN permission.

### Auto Hotspot Pairing

Android does not allow regular apps to route hotspot traffic, so Flow starts a local helper process via Android's **Wireless debugging**. Pairing is only needed once per device:

1. Toggle **Phone Hotspot**, choose **Auto**, and follow the checklist (allow background activity, connect to any Wi-Fi network, allow notifications, enable Developer options).
2. Enable **Wireless debugging**, tap the **Wireless debugging** text (not just the switch) to open its page, and select **Pair device with pairing code** to get a 6-digit code.
3. Keep that dialog open, pull down the notification shade, and enter the 6-digit code into the **Flow** notification.

Notes:

- Enabling Wireless debugging requires an active Wi-Fi connection (Android system restriction). You can disconnect from Wi-Fi once pairing completes.
- After rebooting the phone, connect to any Wi-Fi network briefly so the helper process can start again.
- **USB debugging** stays enabled because the helper process depends on it. You can turn it off whenever you are not using hotspot sharing.

## Building from Source

Built with a single Java file — no Gradle required. Prerequisites:

- JDK 17+
- Android SDK: `build-tools` 34+ and `platforms;android-34`+ (set `ANDROID_HOME` or pass `--sdk` if installed outside default paths)
- [FlClash](https://github.com/chen08209/FlClash/releases) 0.9.5 Android arm64 APK, renamed to `base.apk` in the project directory (or its parent directory). Only `lib/arm64-v8a/libclash.so` is extracted during the build.
  SHA-256: `a5b6d3a59f307c1689b96b757086c59ecd8f3addd99cbc707999db7fba08bd06`
- A signing keystore named `flow.jks` (keystore password matching the key password), passed via the `KEY_PASS` environment variable

Generate a keystore and build:

```bash
keytool -genkeypair -keystore flow.jks -alias app -keyalg RSA -keysize 2048 -validity 10000

# macOS / Linux
KEY_PASS=your-password java tools/Build.java --public
```

Windows PowerShell:

```powershell
$env:KEY_PASS = "your-password"
java tools/Build.java --public
```

The APK is written to `build/Flow.apk`. Self-signed builds use a different signature than official releases and will fail in-app update signature verification; disable **Auto check updates** in settings (or update `REPO` in `Updater.java`).

### Project Layout

| Path | Description |
|---|---|
| `src/io/github/nixnaug/flow/ChainConfig.java` | Proxy chain generation, routing rules, and DNS |
| `src/io/github/nixnaug/flow/ProxyService.java` | VPN and foreground service |
| `src/io/github/nixnaug/flow/Share.java`, `HotspotShell.java` | Hotspot routing and tethering control |
| `src/io/github/nixnaug/flow/Helper.java`, `adb/` | Wireless debugging pairing and helper lifecycle |
| `src/io/github/nixnaug/flow/Updater.java` | GitHub Releases update check and signature verification |
| `assets/index.html` | Offline WebView UI (single file) |
| `libs/core-iface.dex` | Unmodified `libclash.so` Java interface extracted from FlClash 0.9.5 |
| `tools/Build.java` | Build script |
| `dev/` | Simulators and test scripts |

## Privacy

Flow has no backend servers and collects no telemetry. All configuration stays local on the device with Android cloud backup disabled, and the bundled WebView UI runs completely offline with no external assets.

Network requests are only made for:

- Fetching your configured subscription URLs
- Latency checks (`gstatic.com`) and encrypted DNS (`1.1.1.1` / `8.8.8.8` over the proxy; `223.5.5.5` / `1.1.1.1` for resolving proxy server hostnames)
- Checking the current exit IP (`api.ipify.org`, `ipinfo.io`, `ifconfig.me`)
- Checking GitHub API for new releases (can be disabled)

## Credits & License

Licensed under [GPL-3.0](LICENSE). Uses or references the following projects:

- [FlClash](https://github.com/chen08209/FlClash) 0.9.5 (GPL-3.0): proxy core `libclash.so` and Java bindings `libs/core-iface.dex`, unmodified
- [Shizuku-API](https://github.com/RikkaApps/Shizuku-API) (MIT): under `third/shizuku`, with minor lambda rewrites for build-tool compatibility
- [jsQR](https://github.com/cozmo/jsQR) 1.4.0 (Apache-2.0): `assets/jsqr.js`, unmodified
- [prism_ui](https://github.com/chen08209/prism_ui) (GPL-3.0): spring animation parameters for the navigation dock
- Hotspot routing approach inspired by [Shizzi](https://github.com/carlelieser/shizzi) (MIT) and [v2rayNG #5903](https://github.com/2dust/v2rayNG/pull/5903) (GPL-3.0)
- Wireless debugging pairing and shell protocol (`adb/`) implemented from scratch following AOSP adb and BoringSSL SPAKE2 specifications

Please comply with applicable local laws and regulations.
