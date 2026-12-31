#!/bin/bash
# 运行没有窗口的 Mac 测试版。普通用户运行加 --user：不开虚拟网卡，用系统代理。
cd "$(dirname "$0")" || exit 1
# 开两个会互相抢网卡。
if pgrep -x Flow >/dev/null; then echo "Flow 已经开着了，用原来那个窗口就行。要重开，先在那个窗口按 Control+C。"; exit 1; fi
chmod +x Flow 2>/dev/null
xattr -d com.apple.quarantine Flow 2>/dev/null
if [ "$1" = "--user" ]; then exec ./Flow --term; fi
exec sudo ./Flow --term