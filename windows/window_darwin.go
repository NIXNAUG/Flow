//go:build cgo

package main

/*
#cgo CFLAGS: -fobjc-arc -mmacosx-version-min=13.0 -Wno-unused-parameter
#cgo LDFLAGS: -mmacosx-version-min=13.0 -framework Cocoa -framework WebKit -framework UserNotifications
#include <stdlib.h>
#include "window_darwin.h"
*/
import "C"

import (
	"os"
	"runtime"
	"unsafe"
)

// 窗口和菜单栏。画面在 window_darwin.m，这里只传话。

func init() { runtime.LockOSThread() } // 界面必须在主线程

func runFront() {
	if v := os.Getenv("FLOW_SOCKET"); v != "" && os.Geteuid() != 0 {
		coreSocket = v
	}
	C.flowRun()
}

func with(texts []string, use func(c []*C.char)) {
	c := make([]*C.char, len(texts))
	for i, s := range texts {
		c[i] = C.CString(s)
		defer C.free(unsafe.Pointer(c[i]))
	}
	use(c)
}

func openWindow(at string) {
	with([]string{at}, func(c []*C.char) { C.flowOpen(c[0], C.bool(dark())) })
}
func paintTitle(on bool)  { C.flowDark(C.bool(on)) }
func windowVisible() bool { return bool(C.flowVisible()) }
func endApp()             { C.flowEnd() }

func notify(title, text string) {
	with([]string{title, text}, func(c []*C.char) { C.flowNotify(c[0], c[1]) })
}

// confirm 弹一个系统对话框。no 是空串时只有一个按钮。
func confirm(title, text, yes, no string) (ok bool) {
	with([]string{title, text, yes, no}, func(c []*C.char) { ok = bool(C.flowConfirm(c[0], c[1], c[2], c[3])) })
	return ok
}

func showStatus(s coreStatus) {
	look := "off"
	switch {
	case s.Broken || s.Phase == "lost":
		look = "broken"
	case s.Phase == "running":
		look = "on"
	case s.Phase == "pairing":
		look = "wait"
	}
	active := s.Phase == "running" || s.Phase == "pairing"
	with([]string{toJSON(node{"look": look, "line": statusLine(s), "canToggle": s.Phase != "lost", "lang": map[bool]string{true: "zh", false: "en"}[chinese()],
		"toggle": map[bool]string{true: t("停止", "Stop"), false: t("启动", "Start")}[active]})}, func(c []*C.char) { C.flowStatus(c[0]) })
}

//export goReady
func goReady() { go start() }

//export goToggle
func goToggle() {
	go func() { _, _ = askCore("toggle", 0); refresh() }()
}

//export goZh
func goZh() C.bool { return C.bool(chinese()) }

// goStay 关窗口时问：留在菜单栏，还是退出。第一次留下时提示一句。
//
//export goStay
func goStay() C.bool {
	s := current()
	if s.Phase == "" || s.Phase == "lost" {
		return true
	}
	if s.Stay && !s.Hinted {
		go func() {
			_, _ = askCore("hinted", 0)
			notify(t("Flow 还在运行", "Flow is still running"), t("点菜单栏的图标可以打开、停止或退出", "Use the menu bar icon to open, stop, or quit"))
		}()
	}
	return C.bool(s.Stay)
}

//export goLeave
func goLeave() {
	go func() { leave(); endApp() }()
}
