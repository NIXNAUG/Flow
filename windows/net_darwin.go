package main

import (
	"encoding/json"
	"errors"
	"fmt"
	"net"
	"os"
	"os/exec"
	"path/filepath"
	"strconv"
	"strings"
)

// Mac 的虚拟网卡和系统代理。

const (
	systemName    = "darwin"
	installerExt  = ".dmg"
	installerName = "Flow.dmg"
)

func pickTun() string {
	all, _ := net.Interfaces()
	used := []string{}
	for _, i := range all {
		used = append(used, i.Name)
	}
	return freeUtun(used)
}

// skipAdapter 看网络变没变时，不算任何 utun：系统自己就会开好几个，还常常变。
func skipAdapter(name string) bool { return strings.HasPrefix(name, "utun") }

// otherTun 别的 VPN。Mac 上看名字分不出来，所以看去外网的路由走不走别人的虚拟网卡。
func otherTun() string {
	out, err := exec.Command("/sbin/route", "-n", "get", "1.1.1.1").Output()
	if name := macRoute(string(out)); err == nil && strings.HasPrefix(name, "utun") && name != tunName {
		return name
	}
	return ""
}

func tunHelp() string {
	if os.Geteuid() != 0 {
		return t("虚拟网卡需要管理员权限，请用 sudo 运行", "The virtual adapter needs administrator rights. Run with sudo")
	}
	return t("虚拟网卡没有打开，请看日志 "+logPath(), "The virtual adapter did not start. See the log "+logPath())
}

// ---------- 系统代理 ----------

// 改之前把每个网络服务原来的值记下来，停止时还原；上次没来得及还原的，下次启动时还原。
// 还原前先看现在的值是不是 Flow 设的，不是就不动：用户或别的软件后来改过了。

type macMemo struct {
	Port     int
	Services map[string]map[string]macProxy
}

var macKinds = []string{"webproxy", "securewebproxy", "socksfirewallproxy"}

func networksetup(args ...string) (string, error) {
	out, err := exec.Command("/usr/sbin/networksetup", args...).CombinedOutput()
	text := strings.TrimSpace(string(out))
	// 有些错误只写在输出里，退出码仍是 0。
	if err != nil || strings.HasPrefix(text, "**") || strings.Contains(text, "requires admin") {
		return text, fmt.Errorf("networksetup %s: %s", args[0], text)
	}
	return text, nil
}

func proxyMemo() string { return filepath.Join(home, "sysproxy.json") }

func readMemo() (m macMemo, ok bool) {
	data, err := os.ReadFile(proxyMemo())
	return m, err == nil && json.Unmarshal(data, &m) == nil
}

// takeSystemProxy use 为真时指向 Flow；为假时（虚拟网卡开着）把系统代理关掉，免得浏览器还走别的代理软件。
func takeSystemProxy(port int, use bool) error {
	out, err := networksetup("-listallnetworkservices")
	if err != nil {
		return err
	}
	memo, kept := readMemo()
	if !kept {
		memo = macMemo{Services: map[string]map[string]macProxy{}}
	}
	memo.Port = port
	list := macServices(out)
	for _, service := range list {
		if memo.Services[service] != nil {
			continue
		}
		now := map[string]macProxy{}
		for _, kind := range macKinds {
			text, err := networksetup("-get"+kind, service)
			if err != nil {
				return err
			}
			now[kind] = macProxyOf(text)
		}
		text, err := networksetup("-getautoproxyurl", service)
		if err != nil {
			return err
		}
		now["auto"] = macAutoOf(text)
		memo.Services[service] = now
	}
	data, _ := json.Marshal(memo)
	if err := writeFile(proxyMemo(), data); err != nil {
		return err
	}
	var failed error
	run := func(args ...string) { _, err := networksetup(args...); failed = errors.Join(failed, err) }
	for _, service := range list {
		run("-setautoproxystate", service, "off")
		for _, kind := range macKinds {
			if use {
				run("-set"+kind, service, "127.0.0.1", strconv.Itoa(port)) // 设地址的同时就打开了
			} else {
				run("-set"+kind+"state", service, "off")
			}
		}
	}
	if failed != nil && os.Geteuid() != 0 {
		// 普通用户可能没有权限。本机端口照样能用，只是要自己填。
		logLine("proxy " + failed.Error())
		say(t("系统代理没设上。要走代理的程序请自己填 127.0.0.1:"+strconv.Itoa(port), "Could not set the system proxy. Set 127.0.0.1:"+strconv.Itoa(port)+" in each app yourself"))
		return nil
	}
	return failed
}

func restoreSystemProxy() {
	memo, ok := readMemo()
	if !ok {
		return
	}
	failed := false
	run := func(args ...string) {
		if _, err := networksetup(args...); err != nil {
			failed = true
			logLine("proxy " + err.Error())
		}
	}
	for service, before := range memo.Services {
		for _, kind := range macKinds {
			text, err := networksetup("-get"+kind, service)
			now, was := macProxyOf(text), before[kind]
			// 现在是别人设的，或者这个网络服务已经不在了。
			if err != nil || now.On && !now.ours(memo.Port) {
				continue
			}
			if was.Server != "" && was.Port != "" && was.Port != "0" {
				run("-set"+kind, service, was.Server, was.Port)
			}
			if !was.On {
				run("-set"+kind+"state", service, "off")
			}
		}
		if before["auto"].On {
			run("-setautoproxystate", service, "on")
		}
	}
	if !failed {
		_ = os.Remove(proxyMemo())
	}
}
