# 测试

在项目根目录运行。脚本用于 Windows，界面测试使用系统自带的 Edge。

- `powershell -ExecutionPolicy Bypass -File dev\ui\shot.ps1`：给界面的各种状态截图，结果在 `build\ui`
- `powershell -ExecutionPolicy Bypass -File dev\ui\dock.ps1`：底栏拖动、长按、返回键
- `powershell -ExecutionPolicy Bypass -File dev\hotspot-sim\run.ps1 Sim3`：热点逻辑，使用模拟的系统服务。`Sim`、`Sim2` 是另外两组
- `dev/adb`：在电脑上模拟手机，用官方 `adb pair` 核对配对协议。需要 JDK 25 以上
- `dev/core/device`：在手机的 shell 里用真实的核心检查节点和代理链