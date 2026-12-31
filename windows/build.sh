#!/bin/sh
# 在 Linux、Mac 上编译 Windows 版。在项目根目录运行：sh windows/build.sh
# 需要 Go 1.27 及以上。装了 makensis 会顺便做安装包。
set -e
cd "$(dirname "$0")/.."
version=$(sed -n 's/^const version = "\(.*\)"/\1/p' windows/main.go)
out="$PWD/build"
mkdir -p "$out"
CGO_ENABLED=0 GOOS=windows GOARCH=amd64 go build -trimpath -buildvcs=false -tags "with_gvisor no_tailscale no_zerotier no_easytier" -ldflags "-s -w -H windowsgui" -o "$out/Flow.exe" ./windows
echo "完成 $out/Flow.exe"
if command -v makensis >/dev/null; then
  # Mac 上不指定 UTF-8 的话，makensis 读不了脚本里的中文。
  LC_ALL=en_US.UTF-8 makensis -INPUTCHARSET UTF8 -V2 "-DVERSION=$version" "-DEXE=$out/Flow.exe" "-DOUT=$out/Flow-Setup-$version.exe" windows/setup.nsi
  echo "完成 $out/Flow-Setup-$version.exe"
fi
