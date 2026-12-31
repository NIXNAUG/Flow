package main

import (
	"fmt"
	"os"
	"os/exec"
	"os/signal"
	"path/filepath"
	"strings"
	"sync"
	"syscall"
)

// 同一个程序有三种用法：
//
//	Flow            窗口和菜单栏，普通用户运行
//	Flow --core     后台进程，由 launchd 以 root 运行，见 core_darwin.go
//	Flow --term     没有窗口，在终端里运行，用浏览器打开界面，调试用
func main() {
	mode := ""
	if len(os.Args) > 1 {
		mode = os.Args[1]
	}
	switch mode {
	case "--core":
		os.Exit(runCore())
	case "--term":
		runTerm()
	default:
		runFront()
	}
}

// runTerm 普通用户运行时不开虚拟网卡，用系统代理；sudo 运行可以开。
// 环境变量：FLOW_HOME 换数据目录；FLOW_TUN=0 或 1 指定启动时虚拟网卡的开关。
func runTerm() {
	// 没有 IPv6 的网络里也要给虚拟网卡加 IPv6 地址，见 macTun。
	_ = os.Setenv("SKIP_SYSTEM_IPV6_CHECK", "1")
	root := os.Geteuid() == 0
	if root {
		if err := joinGroup(); err != nil {
			fmt.Fprintln(os.Stderr, err)
			os.Exit(1)
		}
	}
	dir := os.Getenv("FLOW_HOME")
	if dir == "" {
		dir = dataDir(root)
	}
	at, err := boot(dir)
	if err != nil {
		fmt.Fprintln(os.Stderr, t("Flow 打不开：", "Flow could not start: ")+err.Error())
		os.Exit(1)
	}
	dropShield()
	if tun := os.Getenv("FLOW_TUN"); tun != "" || !root {
		edit(func(s *settings) { s.Tun = tun == "1" })
	}
	fmt.Println(t("界面在浏览器里打开。没有自动打开的话，复制这个地址：", "The interface opens in your browser. If it does not, copy this address:"))
	fmt.Println(at)
	fmt.Println(t("日志：", "Log: ") + logPath())
	fmt.Println(t("要退出，在这个窗口按 Control+C。直接关掉浏览器不会断开代理。", "Press Control+C here to quit. Closing the browser does not disconnect."))
	openPage(at)

	// 关掉终端窗口也要收尾，不然系统代理和 DNS 还指着 Flow。
	stop := make(chan os.Signal, 1)
	signal.Notify(stop, os.Interrupt, syscall.SIGTERM, syscall.SIGHUP)
	<-stop
	fmt.Println(t("正在还原系统设置…", "Restoring system settings…"))
	quit()
}

// dataDir 以 root 运行时，不往用户能写的目录里写东西。
func dataDir(root bool) string {
	if root {
		return "/Library/Application Support/Flow"
	}
	base, err := os.UserConfigDir()
	if err != nil {
		base = os.TempDir()
	}
	return filepath.Join(base, "Flow")
}

// asUser 用 sudo 运行时，和桌面有关的事仍以原来的用户去做。
func asUser(name string, args ...string) *exec.Cmd {
	if user := os.Getenv("SUDO_USER"); os.Geteuid() == 0 && user != "" && user != "root" {
		return exec.Command("/usr/bin/sudo", append([]string{"-u", user, "--", name}, args...)...)
	}
	return exec.Command(name, args...)
}

func openPage(at string) { _ = asUser("/usr/bin/open", at).Start() }

// systemChinese 每句文字都会问，所以系统语言只查一次。
func systemChinese() bool {
	if coreMode {
		return userZh.Load()
	}
	return readChinese()
}

var readChinese = sync.OnceValue(func() bool {
	out, _ := asUser("/usr/bin/defaults", "read", "-g", "AppleLanguages").Output()
	for line := range strings.Lines(string(out)) {
		if line = strings.Trim(strings.TrimSpace(line), `",()`); line != "" {
			return strings.HasPrefix(line, "zh") // 第一个就是首选语言
		}
	}
	return false
})

// systemDark 浅色时系统里没有这一项，命令会失败。
func systemDark() bool {
	out, err := asUser("/usr/bin/defaults", "read", "-g", "AppleInterfaceStyle").Output()
	return err == nil && strings.TrimSpace(string(out)) == "Dark"
}

func readClipboard() string {
	c := asUser("/usr/bin/pbpaste")
	c.Env = append(os.Environ(), "LANG=en_US.UTF-8")
	out, _ := c.Output()
	return string(out)
}

func writeClipboard(text string) bool {
	c := asUser("/usr/bin/pbcopy")
	c.Env = append(os.Environ(), "LANG=en_US.UTF-8")
	c.Stdin = strings.NewReader(text)
	return c.Run() == nil
}

func updateDir() string { return home }

// runInstaller 后台进程不碰桌面：记下校验值，窗口进程看到后取走，再打开。
func runInstaller(path string) error {
	sum, err := hashFile(path)
	if err == nil {
		installer.Store(sum)
	}
	return err
}
