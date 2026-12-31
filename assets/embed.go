// Package assets 是两个平台共用的界面。安卓由 tools/Build.java 打包，Windows 版在这里编进程序。
package assets

import "embed"

//go:embed index.html jsqr.js flags.js THIRD_PARTY.txt
var Files embed.FS
