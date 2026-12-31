# Privacy

English | [中文](#中文) | [Back to README](README.md)

Flow has no telemetry, analytics, ads, or accounts, and the project runs no servers. Nothing is sent to the developer.

Flow does connect to third parties to do its job. The [table in the README](README.md#privacy-and-network-activity) lists all of them, whether each goes through the chain, and what the other side sees. Their own privacy policies apply. Your proxy node and static IP providers can see the traffic passing through them, except for the content of encrypted connections.

## When Flow Connects by Itself

| Connection | When | How to turn it off |
|---|---|---|
| Latency tests | When you start Flow or test manually, about every 5 minutes while connected, and when the chain drops | Stop Flow |
| Exit IP lookup | After connecting, then about every 5 minutes with the app open | Turn off **Auto refresh** on the dashboard. One lookup after connecting remains |
| Update check | When the app is opened; at most once every 6 hours on macOS and every 12 hours on Android | Turn off **Auto check updates** in **Settings** |

Subscriptions are downloaded only when you add or refresh them. The request identifies itself as `clash.meta`, so that the provider returns a compatible format. Update checks on Windows and macOS include the Flow version.

## What Is Stored on Your Device

| System | Location | Who can read it |
|---|---|---|
| Android | The app's private storage, excluded from system backup | Flow |
| Windows | `%LOCALAPPDATA%\Flow` | Your Windows account and administrators |
| macOS | `/Library/Application Support/Flow` | Administrators |

It contains:

- **Settings**: subscription URLs, nodes, and the static IP with its username and password. They are not encrypted.
- **Hostname cache**, `core/cache.db`: the core keeps the hostnames of sites you visited, so that connections still work after a restart.
- **Log**, `flow.log`, on Windows and macOS: warnings and errors, including the hostnames of failed connections. It starts over each time Flow starts and stops growing at 2 MB. It cannot be turned off. On Android, Flow writes no log file, only messages to the system log.

## Deleting It

- **Android**: Clear Flow's storage in the system settings, or uninstall it.
- **Windows**: Quit Flow, then delete `flow.log` and `core\cache.db`, or the whole folder to remove everything.
- **macOS**: Click **Remove background service** in **Settings**, quit Flow, then delete the folder. Flow asks to install the service again the next time you open it.

The Windows uninstaller asks whether to delete this folder and keeps it by default. On macOS, it stays until you delete it.

## Permissions

- **Android**: VPN connection; notifications; camera, to scan QR codes; installing packages, for updates; starting after a reboot; running in the background. Auto hotspot mode also uses permission to change secure system settings, see [Hotspot Sharing](docs/hotspot.md).
- **Windows**: Administrator rights, to create the virtual adapter and, while connected, add filter rules that block connections bypassing it.
- **macOS**: Your password once, to install the background service, which runs as root to create the virtual adapter and, while connected, add firewall rules that block connections bypassing it.

---

## 中文

[English](#privacy) | [返回 README](README_ZH.md)

Flow 没有遥测、统计、广告和账号，项目也不运营服务器，不会向开发者发送任何内容。

Flow 工作时会连接第三方。[README 里的表格](README_ZH.md#隐私与网络行为) 列出了全部地址、走不走链路，以及对方能看到什么。这些第三方适用它们自己的隐私政策。代理节点和静态 IP 的服务商能看到经过它们的流量，但看不到加密连接的内容。

### Flow 什么时候会自己联网

| 连接 | 时间 | 怎么关闭 |
|---|---|---|
| 测速 | 启动或手动测速时；连接期间约每 5 分钟一次；链路断开时 | 停止 Flow |
| 查询出口 IP | 连接后；App 打开时约每 5 分钟一次 | 在仪表盘关闭「自动刷新」。连接后的那一次仍会查询 |
| 检查更新 | 打开 App 时；Mac 版最多 6 小时一次，安卓版最多 12 小时一次 | 在「设置」里关闭「自动检查更新」 |

只有添加或刷新订阅时才会下载订阅。请求的标识是 `clash.meta`，这样服务商会返回兼容的格式。Windows 版和 Mac 版检查更新时会带上 Flow 的版本号。

### 本机保存了什么

| 系统 | 位置 | 谁能读 |
|---|---|---|
| Android | 应用的私有目录，不参与系统备份 | Flow |
| Windows | `%LOCALAPPDATA%\Flow` | 你的 Windows 账号和管理员 |
| macOS | `/Library/Application Support/Flow` | 管理员 |

其中有：

- **设置**：订阅链接、节点，以及静态 IP 和它的用户名、密码。没有加密。
- **域名缓存** `core/cache.db`：代理核心会保存访问过的域名，这样重启后连接仍然正常。
- **日志** `flow.log`（Windows 和 macOS）：记录警告和错误，包括连接失败的域名。每次启动重新开始，到 2 MB 就不再增加，不能关闭。安卓版不写日志文件，只写系统日志。

### 怎么清除

- **Android**：在系统设置里清除 Flow 的存储数据，或者卸载。
- **Windows**：退出 Flow，删除 `flow.log` 和 `core\cache.db`；要全部清除就删除整个文件夹。
- **macOS**：在「设置」里点「卸载后台程序」，退出 Flow，再删除这个文件夹。下次打开 Flow 时会再次要求安装后台程序。

Windows 版卸载时会问要不要删除这个文件夹，默认保留。Mac 版要自己删除。

### 权限

- **Android**：建立 VPN 连接；发送通知；相机，用来扫码；安装应用，用来更新；开机启动；后台运行。热点的自动模式还会用到修改系统安全设置的权限，见 [热点共享](docs/zh/hotspot.md)。
- **Windows**：管理员权限，用来建立虚拟网卡，并在连接期间添加筛选规则，拦住绕过虚拟网卡的连接。
- **macOS**：输入一次开机密码，用来安装后台程序。它以 root 身份运行，负责建立虚拟网卡，并在连接期间添加防火墙规则，拦住绕过虚拟网卡的连接。

中英文内容不一致时，以英文版为准。
