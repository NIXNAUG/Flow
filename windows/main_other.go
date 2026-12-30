//go:build !windows

package main

import (
	"fmt"
	"os"
	"os/signal"
)

// 在 Linux、Mac 上只启动后端并打印界面地址，用来测试，不打开虚拟网卡。
func main() {
	dir := os.Getenv("FLOW_HOME")
	if dir == "" {
		dir = filepathTemp()
	}
	if link := os.Getenv("FLOW_TEST_URL"); link != "" {
		testURL = link
	}
	if link := os.Getenv("FLOW_IP_URL"); link != "" {
		ipSites = []string{link}
	}
	at, err := boot(dir)
	if err != nil {
		fmt.Fprintln(os.Stderr, err)
		os.Exit(1)
	}
	fmt.Println(at)
	stop := make(chan os.Signal, 1)
	signal.Notify(stop, os.Interrupt)
	<-stop
	quit()
}

func filepathTemp() string            { d, _ := os.MkdirTemp("", "flow"); return d }
func systemChinese() bool             { return os.Getenv("FLOW_LANG") != "en" }
func readClipboard() string           { return os.Getenv("FLOW_CLIP") }
func writeClipboard(string) bool      { return true }
func paintTitle(bool)                 {}
func takeSystemProxy(int, bool) error { return nil }
func restoreSystemProxy()             {}
func updateDir() string               { return home }
func runInstaller(string) error       { return nil }
