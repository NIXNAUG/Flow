#!/bin/bash
# 在 Mac 上编译 Flow.app 并做成 dmg。在项目根目录运行：bash macos/build.sh
# 需要 Go 1.27 及以上和苹果命令行工具。只做 Apple 芯片。
# 签名：默认临时签名。有 Developer ID 时设 FLOW_SIGN=证书名，再设 FLOW_NOTARY=notarytool 存在钥匙串里的配置名就会公证。
set -euo pipefail
cd "$(dirname "$0")/.."
version=$(sed -n 's/^const version = "\(.*\)"/\1/p' windows/main.go)
out=$PWD/build/mac; app=$out/stage/Flow.app; dmg=$PWD/build/Flow-$version.dmg
rm -rf "$out"; mkdir -p "$app/Contents/MacOS" "$app/Contents/Resources" "$out/Flow.iconset"

export MACOSX_DEPLOYMENT_TARGET=13.0 CGO_CFLAGS="-O2 -mmacosx-version-min=13.0" CGO_LDFLAGS="-mmacosx-version-min=13.0"
CGO_ENABLED=1 GOOS=darwin GOARCH=arm64 go build -trimpath -buildvcs=false -tags "with_gvisor no_tailscale no_zerotier no_easytier" -ldflags "-s -w" -o "$app/Contents/MacOS/Flow" ./windows

sed "s/VERSION/$version/" macos/Info.plist > "$app/Contents/Info.plist"
for s in 16 32 128 256 512; do
  sips -z $s $s macos/icon.png --out "$out/Flow.iconset/icon_${s}x$s.png" >/dev/null
  sips -z $((s*2)) $((s*2)) macos/icon.png --out "$out/Flow.iconset/icon_${s}x$s@2x.png" >/dev/null
done
iconutil -c icns -o "$app/Contents/Resources/Flow.icns" "$out/Flow.iconset"
cp LICENSE assets/THIRD_PARTY.txt "$app/Contents/Resources/"
xattr -cr "$app"

if [ -n "${FLOW_SIGN:-}" ]; then
  codesign --force --options runtime --timestamp -s "$FLOW_SIGN" "$app"
else
  codesign --force -s - "$app"
fi
codesign --verify --deep --strict "$app"

ln -s /Applications "$out/stage/Applications"
cp macos/README.txt "$out/stage/先看这里.txt"
rm -f "$dmg"
hdiutil create -quiet -volname Flow -srcfolder "$out/stage" -format UDZO "$dmg"
if [ -n "${FLOW_SIGN:-}" ] && [ -n "${FLOW_NOTARY:-}" ]; then
  codesign --timestamp -s "$FLOW_SIGN" "$dmg"
  xcrun notarytool submit "$dmg" --keychain-profile "$FLOW_NOTARY" --wait
  xcrun stapler staple "$dmg"
fi
echo "完成 $dmg"
