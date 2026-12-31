//go:build !windows && !darwin

package main

import (
	"fmt"
	"os"
	"os/signal"
)

// 在 Linux 上只启动后端并打印界面地址，用来测试。默认不打开虚拟网卡，设环境变量 FLOW_TUN=1 才打开。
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
	edit(func(s *settings) { s.Tun = os.Getenv("FLOW_TUN") == "1" })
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
func systemDark() bool                { return false }
func paintTitle(bool)                 {}
func takeSystemProxy(int, bool) error { return nil }
func restoreSystemProxy()             {}
func updateDir() string               { return home }
func runInstaller(string) error       { return nil }
func raiseShield(string) error        { return nil }
func tendShield() error               { return nil }
func dropShield()                     {}
