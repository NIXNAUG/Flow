#!/bin/bash
# 在 Mac 上双击运行：检查、编译、打成 dmg，结果写进旁边的「结果.txt」。
# 双击打不开时，在「终端」里输入 bash 和一个空格，把这个文件拖进去，回车。
here=$(cd "$(dirname "$0")" && pwd)
# 可以放在源码的 macos 目录里，也可以放在源码文件夹旁边。
if [ -f "$here/../go.mod" ]; then src=$(cd "$here/.." && pwd); else src=$here/Flow; fi
log=$here/结果.txt
: > "$log"
say() { echo "$1" | tee -a "$log"; }
stop() { say "没有打成：$1"; echo; read -r -p "按回车关闭" _; exit 1; }

say "Flow 打包  $(date '+%Y-%m-%d %H:%M')  macOS $(sw_vers -productVersion)  $(uname -m)"
if [ "$src" = "$here/Flow" ] && [ -f "$here/Flow-源码.tar.gz" ] && [ ! -e "$src" ]; then tar -xzf "$here/Flow-源码.tar.gz" -C "$here" && say "已解开源码"; fi
[ -f "$src/go.mod" ] || stop "找不到源码文件夹 Flow，它要和这个文件放在一起"
xcode-select -p >/dev/null 2>&1 || { xcode-select --install; stop "缺苹果命令行工具。已经弹出安装窗口，装好后再双击一次"; }
me=$HOME
# 源码外面的某一层有「工具」文件夹的话，先用里面的 Go。
up=$src
while [ "$up" != / ]; do
  up=$(dirname "$up")
  if [ -f "$up/工具/flow-env.sh" ]; then . "$up/工具/flow-env.sh"; break; fi
done
command -v go >/dev/null || for d in /opt/homebrew/bin /usr/local/go/bin /usr/local/bin "$HOME/go/bin" "$HOME/sdk"/go1.*/bin "$HOME/.local/go/bin" "$HOME/go-sdk/go/bin"; do [ -x "$d/go" ] && PATH=$d:$PATH; done
export PATH
command -v go >/dev/null || stop "找不到 Go。到 https://go.dev/dl/ 安装 1.27 以上的版本"
say "用的是 $(go version)"
cd "$src" || stop "进不去源码文件夹"
version=$(sed -n 's/^const version = "\(.*\)"/\1/p' windows/main.go)
tags="with_gvisor no_tailscale no_zerotier no_easytier"

echo "先检查（第一次要下载依赖，会久一点）…"
go test -tags "$tags" -run 'TestGolden|TestMacNoLeak|TestNetworkSetup|TestCleanNodes|TestCoreRejects|TestStore|TestProtocols' ./windows >> "$log" 2>&1 || stop "自带检查没通过，看上面的结果"
say "正常  自带检查通过"

echo "开始编译…"
bash macos/build.sh >> "$log" 2>&1 || stop "编译或签名出错，看上面的结果"
app=build/mac/stage/Flow.app; made=build/Flow-$version.dmg
[ -f "$made" ] || stop "没有生成 dmg"
hdiutil verify -quiet "$made" && say "正常  dmg 完整" || stop "dmg 坏了"
codesign --verify --deep --strict "$app" && say "正常  签名有效" || stop "签名不对"
say "正常  芯片：$(lipo -archs "$app/Contents/MacOS/Flow")"
[ "$(plutil -extract CFBundleShortVersionString raw "$app/Contents/Info.plist")" = "$version" ] && say "正常  版本 $version" || stop "版本号对不上"
if LC_ALL=C grep -aq "$me" "$app/Contents/MacOS/Flow"; then say "注意  程序里带着这台 Mac 的用户目录，先不要公开"; else say "正常  没有带上这台 Mac 的用户目录"; fi
cp -f "$made" "$here/Flow-$version.dmg"
say "SHA-256  $(shasum -a 256 "$here/Flow-$version.dmg" | cut -c1-64)"
say "打好了：Flow-$version.dmg  $(du -h "$here/Flow-$version.dmg" | cut -f1 | tr -d ' ')"
open -R "$here/Flow-$version.dmg"
echo; read -r -p "按回车关闭" _
