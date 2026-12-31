//go:build !cgo

package main

import (
	"fmt"
	"os"
)

// 没有 cgo 就没有窗口，只剩 --core 和 --term。在别的电脑上检查能不能编译时用。

func runFront() {
	fmt.Fprintln(os.Stderr, "built without a window, use --term")
	os.Exit(1)
}

func openWindow(string)                           {}
func paintTitle(bool)                             {}
func windowVisible() bool                         { return false }
func endApp()                                     { os.Exit(0) }
func notify(string, string)                       {}
func confirm(string, string, string, string) bool { return false }
func showStatus(coreStatus)                       {}
