# Building and Project Layout

English | [中文](zh/building.md) | [Back to README](../README.md)

## Android

The project does not use Gradle. `tools/Build.java` compiles, packages, and signs the app.

### Prerequisites

- JDK 17 or later
- Android SDK with `build-tools` 34 or later and `platforms;android-34` or later. Set `ANDROID_HOME` or pass `--sdk` if it is not in the default location
- The Android arm64 APK of [FlClash](https://github.com/chen08209/FlClash/releases) 0.9.5, renamed to `base.apk` and placed in the project directory or its parent. Only `lib/arm64-v8a/libclash.so` is extracted from it
- A signing keystore named `flow.jks`, with the same password for the keystore and the key

The build checks the SHA-256 of `base.apk` and stops if it differs:

```text
a5b6d3a59f307c1689b96b757086c59ecd8f3addd99cbc707999db7fba08bd06
```

### Packaging

```bash
# Generate a signing key (once)
keytool -genkeypair -keystore flow.jks -alias app -keyalg RSA -keysize 2048 -validity 10000

# macOS / Linux
KEY_PASS=your-password java tools/Build.java
```

```powershell
# Windows PowerShell
$env:KEY_PASS = "your-password"
java tools/Build.java
```

The APK is written to `build/Flow.apk`.

> No static IP is included by default. `--private` writes the static IP, username, and password from `private.properties` into the APK. Such an APK is for your own use only; do not give it to others.

| Option | Description |
|---|---|
| `--private` | Includes the static IP from `private.properties`, for your own use |
| `--public` | Leaves out the static IP, same as the default |
| `--debug` | Builds a debuggable APK |
| `--install` | Installs and opens the app through adb after building |
| `--base`, `--sdk`, `--platform`, `--key`, `--out` | Set the corresponding file or directory |
| `--aidl` | Regenerates the interface code after an `.aidl` change |

Builds signed with your own key cannot install official updates. Turn off **Auto check updates** in **Settings**, or change `REPO` in `Updater.java`.

## Windows

Requires [Go](https://go.dev/dl/) 1.27 or later, and [NSIS](https://nsis.sourceforge.io/) 3 for the installer.

```powershell
powershell -ExecutionPolicy Bypass -File windows\build.ps1
```

The program is written to `build/Flow.exe`, and `build/Flow-Setup-<version>.exe` is created if NSIS is installed. Use `sh windows/build.sh` to cross-compile on Linux or macOS.

## macOS

Requires a Mac with Apple silicon, [Go](https://go.dev/dl/) 1.27 or later, and the Xcode command line tools (`xcode-select --install`). The window uses system frameworks, so it can only be built on a Mac.

Double-click `macos/build-dmg.command`, or run:

```bash
bash macos/build.sh
```

The disk image is written to `build/Flow-<version>.dmg`. It is ad-hoc signed by default. With an Apple developer account, set `FLOW_SIGN` to the certificate and `FLOW_NOTARY` to the notarization profile in your keychain.

## Tests

```bash
# Windows and macOS code, run in the project directory
go test -tags "with_gvisor no_tailscale no_zerotier no_easytier" ./windows

# Android connection logic, on a computer with a simulated core
bash dev/service-sim/run.sh
```

Both include real-time tests that drop the node or the static IP and check that nothing connects directly. They use local fake servers and do not need nodes or a network connection. More scripts are described in [dev/README.md](../dev/README.md) (Chinese).

The macOS firewall test needs root and a network connection, so it is skipped by default. With Flow and other VPNs stopped, build it and run it with `sudo`. Other apps lose their network for about 20 seconds:

```bash
go test -c -tags "with_gvisor no_tailscale no_zerotier no_easytier" -o build/flow.test ./windows
sudo build/flow.test -test.run TestShieldReal -test.v
```

The Windows test of the same name needs administrator rights and a network connection, and is also skipped by default. With Flow and other VPNs stopped, run it in PowerShell as administrator:

```powershell
$env:FLOW_SHIELD_REAL = "1"
go test -tags "with_gvisor no_tailscale no_zerotier no_easytier" -run TestShieldReal -v ./windows
```

## Reproducible Builds

`Flow.exe` can be reproduced: with the same source and the same Go version, `windows/build.sh` gives the same file regardless of the directory. From 26.4.1, `SHA256SUMS` on the release page includes the SHA-256 of `Flow.exe` as well as the packages, and the release notes state the Go version. To compare, build from the release tag and check your `build/Flow.exe`, or the installed `C:\Program Files\Flow\Flow.exe`.

The installer, the disk image, and the APK cannot be compared byte for byte, because they contain timestamps or a signature. For the APK, compare the files inside it instead.

## How It Works

Flow creates one static IP outbound per proxy node and points it at that node with mihomo's `dialer-proxy`. Test requests travel the whole chain, so the latency in the list is the latency of the route in use.

All versions share the same interface and the same version of the proxy core. On macOS, the background service runs as root and only accepts calls from root and the logged-in user. On Windows and macOS, the interface is served on `127.0.0.1` only, at an address containing a random token. The hotspot helper on Android only accepts calls from shell (uid 2000) and root (uid 0).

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
| `windows/*_darwin.*`, `macos/` | macOS version: background service, window, and packaging scripts |
| `assets/index.html` | User interface, shared by all platforms |
| `libs/core-iface.dex` | Java interface of `libclash.so` |
| `tools/Build.java` | Android build tool |
| `dev/` | Test scripts, see [dev/README.md](../dev/README.md) (Chinese) |
