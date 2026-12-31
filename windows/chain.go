package main

import (
	"encoding/json"
	"errors"
	"regexp"
	"strings"
)

// 生成核心配置，和安卓版的 ChainConfig.java 保持一致：本机 → 机场节点 → 静态 IP → 目标网站。
// 每个机场节点对应一份静态 IP 副本，用 dialer-proxy 指向该节点，测到的就是整条链路的延时。

const (
	groupExit  = "出口"
	groupAuto  = "自动择优"
	copyPrefix = "静态ip ⇐ "
)

// tunName 虚拟网卡的名字，每次打开前由 pickTun 定。
var tunName = "Flow"

// 测试时会换成假网站。
var testURL = "https://www.gstatic.com/generate_204"

type node = map[string]any

// 机场常见的「信息节点」（剩余流量、到期时间、官网等），不能当中转。
var junk = regexp.MustCompile(`(?i)剩余|流量|到期|过期|官网|套餐|订阅|重置|客服|公告|Traffic|Expire|Reset|Website`)

var notRelay = map[string]bool{"direct": true, "reject": true, "reject-drop": true, "dns": true, "pass": true, "compatible": true, "rematch": true}

// 核心自己占用的名字，节点叫这些会让核心拒绝整份配置。
var builtIn = map[string]bool{"DIRECT": true, "REJECT": true, "REJECT-DROP": true, "PASS": true, "PASS-RULE": true, "COMPATIBLE": true, "GLOBAL": true, groupExit: true, groupAuto: true}

func str(n node, key string) string {
	s, _ := n[key].(string)
	return s
}

// cleanNodes 去掉信息节点、重名节点、和核心内置名字相同的节点，以及指向不存在节点或绕成一圈的 dialer-proxy。
// 绕圈的只去掉 dialer-proxy，不丢节点：出口由最后一跳决定，不会变；连不上的测延时时会被淘汰。
// 丢节点反而可能把别的节点正常依赖的那个也丢掉。
func cleanNodes(raw []node) []node {
	kept, names := []node{}, map[string]bool{}
	for _, n := range raw {
		name, kind := str(n, "name"), strings.ToLower(str(n, "type"))
		if name == "" || kind == "" || notRelay[kind] || junk.MatchString(name) || strings.HasPrefix(name, copyPrefix) {
			continue
		}
		if builtIn[name] || names[name] {
			continue
		}
		names[name] = true
		one := node{}
		for k, v := range n {
			one[k] = v
		}
		kept = append(kept, one)
	}
	next := map[string]string{}
	for _, n := range kept {
		if via := str(n, "dialer-proxy"); names[via] {
			next[str(n, "name")] = via
		} else {
			delete(n, "dialer-proxy")
		}
	}
	for _, n := range kept {
		if looped(str(n, "name"), next) {
			delete(n, "dialer-proxy")
		}
	}
	return kept
}

// looped 顺着 dialer-proxy 走，会不会回到自己。只是通向一个圈、自己不在圈里的不算。
func looped(name string, next map[string]string) bool {
	at := next[name]
	for i := 0; at != "" && i < len(next); i++ {
		if at == name {
			return true
		}
		at = next[at]
	}
	return false
}

type chain struct {
	exit node // 静态 IP；nil 表示没填，直接走机场节点
	port int
	tun  bool
	// 哪个系统、网卡叫什么，决定虚拟网卡那段怎么写。
	system, device string
}

func (c chain) build(nodes []node) ([]byte, error) {
	if len(nodes) == 0 {
		return nil, errors.New(t("没有可用的机场节点", "No available proxy nodes"))
	}
	proxies, names := []node{}, []string{}
	for _, n := range nodes {
		via := str(n, "name")
		if c.exit == nil {
			names = append(names, via)
			continue
		}
		one := node{}
		for k, v := range c.exit {
			one[k] = v
		}
		one["name"], one["dialer-proxy"] = copyPrefix+via, via
		if str(c.exit, "type") != "http" {
			one["udp"] = true
		}
		proxies = append(proxies, one)
		names = append(names, copyPrefix+via)
	}
	proxies = append(proxies, nodes...)

	config := node{
		"mixed-port":        c.port,
		"allow-lan":         false,
		"bind-address":      "*",
		"mode":              "rule",
		"log-level":         "warning",
		"ipv6":              false,
		"unified-delay":     true,
		"tcp-concurrent":    true,
		"find-process-mode": "off",
		"geo-auto-update":   false,
		"profile":           node{"store-selected": false, "store-fake-ip": true},
		"dns":               dns(),
		"proxies":           proxies,
		"proxy-groups": []node{
			{"name": groupExit, "type": "select", "proxies": append([]string{groupAuto}, names...)},
			{"name": groupAuto, "type": "url-test", "url": testURL, "interval": 600, "tolerance": 0, "lazy": true, "proxies": names},
		},
		"rules": rules,
	}
	if c.tun && c.system == "darwin" {
		macTun(config, c.device)
	} else if c.tun {
		config["tun"] = node{
			"enable": true, "device": c.device, "stack": "gvisor", "mtu": 1500,
			"auto-route": true, "auto-detect-interface": true,
			// 拦住 IPv6，DNS 不走别的网卡。绕过虚拟网卡的 IPv4 连接它不拦，由 shield_windows.go 拦。
			"strict-route": true,
			"dns-hijack":   []string{"any:53", "tcp://any:53"},
		}
	}
	return json.Marshal(config)
}

// idleConfig 停止后下发：没有任何出口，核心不再在后台测速。
func idleConfig() []byte {
	b, _ := json.Marshal(node{"mode": "rule", "log-level": "warning", "rules": []string{"MATCH,REJECT"}})
	return b
}

// 域名都交给静态 IP 那端解析；本地只解析机场节点自己的域名，不然连不上机场。
func dns() node {
	return node{
		"enable": true, "ipv6": false, "enhanced-mode": "fake-ip", "fake-ip-range": "198.18.0.1/16",
		"fake-ip-filter":          []string{"*.lan", "*.local", "+.arpa", "+.msftconnecttest.com", "+.msftncsi.com"},
		"default-nameserver":      []string{"223.5.5.5", "1.1.1.1"},
		"nameserver":              []string{"https://1.1.1.1/dns-query#" + groupExit, "https://8.8.8.8/dns-query#" + groupExit},
		"proxy-server-nameserver": []string{"https://223.5.5.5/dns-query", "https://1.1.1.1/dns-query"},
		"direct-nameserver":       []string{"system", "223.5.5.5"},
	}
}

var rules = []string{
	"IP-CIDR,127.0.0.0/8,REJECT,no-resolve",
	"DOMAIN,localhost,REJECT",
	// 只有局域网直连。
	"DOMAIN-SUFFIX,local,DIRECT",
	"DOMAIN-SUFFIX,lan,DIRECT",
	"IP-CIDR,10.0.0.0/8,DIRECT,no-resolve",
	"IP-CIDR,172.16.0.0/12,DIRECT,no-resolve",
	"IP-CIDR,192.168.0.0/16,DIRECT,no-resolve",
	"IP-CIDR,169.254.0.0/16,DIRECT,no-resolve",
	"IP-CIDR,224.0.0.0/4,DIRECT,no-resolve",
	"IP-CIDR6,fc00::/7,DIRECT,no-resolve",
	"IP-CIDR6,fe80::/10,DIRECT,no-resolve",
	"IP-CIDR6,ff00::/8,DIRECT,no-resolve",
	// QUIC 走两层代理又慢又容易断，拒绝后浏览器会立刻改用 TCP。
	"AND,((NETWORK,UDP),(DST-PORT,443)),REJECT",
	"MATCH," + groupExit,
	// 核心遇到不支持 UDP 的出口会继续往下匹配，匹配不到就直连；这一条堵住泄漏。
	"MATCH,REJECT",
}
