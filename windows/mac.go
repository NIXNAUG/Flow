package main

import (
	"errors"
	"slices"
	"strconv"
	"strings"
	"time"

	"github.com/metacubex/mihomo/tunnel/statistic"
)

// Mac 版用到、但不碰系统的部分，放在这里三个平台都能测。

// macTun Mac 上照搬 Windows 的虚拟网卡配置会漏：核心在 Mac 上没有 strict-route，IPv6 会直连，
// DNS 会发给路由器。所以给虚拟网卡加上 IPv6 地址把 IPv6 收进来再拒绝，并让核心接管系统 DNS。
// 解析配置之前要设环境变量 SKIP_SYSTEM_IPV6_CHECK=1，不然没有 IPv6 的网络里地址会被去掉。
func macTun(config node, device string) {
	config["ipv6"] = true
	config["tun"] = node{
		"enable": true, "device": device, "stack": "gvisor", "mtu": 1500,
		"auto-route": true, "auto-detect-interface": true,
		"inet6-address": []string{"fdfe:dcba:9876::1/126"},
		"dns-mode":      "hijack",
		"dns-hijack":    []string{"any:53", "tcp://any:53"},
	}
	at := slices.Index(rules, "MATCH,"+groupExit)
	config["rules"] = slices.Insert(slices.Clone(rules), at, "IP-CIDR6,::/0,REJECT,no-resolve")
}

// freeUtun 挑一个没被占用的网卡名。Mac 上只能叫 utun 加数字，系统自己会用掉前几个。
func freeUtun(used []string) string {
	for n := 20; ; n++ {
		if name := "utun" + strconv.Itoa(n); !slices.Contains(used, name) {
			return name
		}
	}
}

// macRoute 读 route -n get 的结果：走哪张网卡。
func macRoute(out string) string { return field(out, "interface") }

func field(out, key string) string {
	for line := range strings.Lines(out) {
		if name, value, ok := strings.Cut(line, ":"); ok && strings.TrimSpace(name) == key {
			return strings.TrimSpace(value)
		}
	}
	return ""
}

// ---------- 防止绕过虚拟网卡 ----------

// shieldGroup Flow 自己的连接用的组号，随便挑的，系统里没有这个组。
const shieldGroup = 26420

// 和 rules 里直连的那些一样，再加上广播。
var macLocal = []string{"10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "169.254.0.0/16", "224.0.0.0/4", "255.255.255.255", "fc00::/7", "fe80::/10", "ff00::/8"}

// shieldRules 防火墙规则，从上到下第一条对得上的算数。只管出去的：没有回应，外面连进来的也建立不了。
// 用 return 是让被拦的程序马上知道连不上，好去重连；重连就走虚拟网卡了。
func shieldRules(device string, nearby []string) string {
	return strings.Join([]string{
		"pass out quick on lo0 all no state",
		"pass out quick on " + device + " all no state",
		"pass out quick proto { tcp udp } from any to any group " + strconv.Itoa(shieldGroup) + " no state",
		// 局域网里的路由器也能查域名，从那里查就漏了。
		"block return out quick proto { tcp udp } from any to any port { 53 853 }",
		"pass out quick from any to { " + strings.Join(append(slices.Clone(macLocal), nearby...), " ") + " } no state allow-opts",
		"block return out quick all",
	}, "\n") + "\n"
}

// ---------- 连着的时候 ----------

// checkup 每 30 秒测一次当前线路。有的静态 IP 坏了仍接受连接、马上又关掉，日志里看不出连接失败，只能主动测。
func (e *core) checkup() {
	if e.hunting.Load() > 0 || !e.is(func() bool { return e.running && !e.broken && !e.busy && !e.quiet }) {
		return
	}
	name := e.pinned()
	if name == "" {
		name = e.via()
	}
	if delay := e.probe(e.alive(), e.target(name), lineTimeout, 1); delay == failed {
		e.suspect()
	}
}

// resume 后台进程意外退出后接上：先挡住流量，再找能用的线路，不能像平时那样测通了才接管。
func (e *core) resume() {
	e.set(func() {
		e.starting, e.problem = true, ""
		e.renew()
	})
	e.post(func() {
		for !e.cancelled() {
			err := e.block()
			if err == nil {
				return
			}
			logLine("core resume " + err.Error())
			e.set(func() { e.problem = err.Error() })
			time.Sleep(time.Second)
		}
	})
}

func (e *core) block() error {
	if other := otherTun(); other != "" && get().Tun {
		return errors.New("other adapter " + other)
	}
	port, err := freePort()
	if err != nil {
		return err
	}
	e.set(func() { e.port = port })
	if _, err = e.configure(true, get().Tun); err != nil {
		return err
	}
	e.set(func() {
		e.running, e.starting, e.exposed, e.since = true, false, "", time.Now()
		e.ip, e.geo, e.ipFailed = "", "", false
	})
	e.mark("")
	e.alarm.reset()
	statistic.DefaultManager.ResetStatistic()
	e.seek()
	return nil
}

// ---------- networksetup 的输出 ----------

// macServices 所有启用的网络服务。第一行是说明，带 * 的是停用的。
func macServices(out string) []string {
	list := []string{}
	for i, line := range strings.Split(strings.TrimSpace(out), "\n") {
		if line = strings.TrimSpace(line); i > 0 && line != "" && !strings.HasPrefix(line, "*") {
			list = append(list, line)
		}
	}
	return list
}

type macProxy struct {
	On           bool
	Server, Port string
}

func (p macProxy) ours(port int) bool {
	return p.On && p.Server == "127.0.0.1" && p.Port == strconv.Itoa(port)
}

func macProxyOf(out string) macProxy {
	return macProxy{On: field(out, "Enabled") == "Yes", Server: field(out, "Server"), Port: field(out, "Port")}
}

func macAutoOf(out string) macProxy {
	p := macProxy{On: field(out, "Enabled") == "Yes", Server: field(out, "URL")}
	if p.Server == "(null)" {
		p.Server = ""
	}
	return p
}
