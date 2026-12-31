//go:build !darwin

package main

import "strings"

const systemName = "windows"

func pickTun() string { return "Flow" }

// skipAdapter 看网络变没变时，不算自己的虚拟网卡。
func skipAdapter(name string) bool { return name == tunName }

// otherTun 别的代理软件开着的虚拟网卡。
func otherTun() string {
	for _, i := range adapters() {
		switch strings.ToLower(i.Name) {
		case "meta", "mihomo", "clash", "flclash", "verge", "utun", "singbox_tun", "sing-box", "sing-tun", "v2ray", "xray", "xray_tun", "nekoray-tun", "hiddify":
			return i.Name
		}
	}
	return ""
}

func tunHelp() string {
	return t("虚拟网卡没有打开。请用管理员身份运行，或看日志 "+logPath(), "The virtual adapter did not start. Run as administrator, or see the log "+logPath())
}

func raiseShield(string) error { return nil }
func tendShield() error        { return nil }
func dropShield()              {}

const (
	installerExt  = ".exe"
	installerName = "Flow-Setup.exe"
)
