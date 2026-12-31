package main

import (
	"bytes"
	"encoding/json"
	"flag"
	"os"
	"path/filepath"
	"testing"

	"github.com/metacubex/mihomo/hub/executor"
)

// 生成的核心配置存在 testdata 里逐字比对。确实要改配置时，加 -golden 重新存一份。
var golden = flag.Bool("golden", false, "重新保存 testdata 里的配置")

func sample(system string, tun, exit bool) []byte {
	c := chain{port: 7890, tun: tun, system: system, device: "Flow"}
	if system == "darwin" {
		c.device = "utun20"
	}
	if exit {
		c.exit = node{"type": "socks5", "server": "203.0.113.42", "port": 443, "username": "u", "password": "p"}
	}
	b, _ := c.build([]node{fake("甲", ""), fake("乙", "甲")})
	return b
}

func TestGolden(t *testing.T) {
	coreHome()
	t.Setenv("SKIP_SYSTEM_IPV6_CHECK", "1")
	for name, got := range map[string][]byte{
		"windows-tun": sample("windows", true, true), "windows-proxy": sample("windows", false, true), "windows-noexit": sample("windows", true, false),
		"mac-tun": sample("darwin", true, true), "mac-proxy": sample("darwin", false, true),
	} {
		file := filepath.Join("testdata", name+".json")
		if *golden {
			_ = os.MkdirAll("testdata", 0o755)
			if err := os.WriteFile(file, append(got, '\n'), 0o644); err != nil {
				t.Fatal(err)
			}
		}
		want, err := os.ReadFile(file)
		if err != nil {
			t.Fatal(err)
		}
		if !bytes.Equal(bytes.TrimSpace(want), got) {
			t.Errorf("%s 和存下的不一样", name)
		}
		cfg, err := executor.ParseWithBytes(got)
		if err != nil {
			t.Errorf("%s：核心不接受：%v", name, err)
		} else if name == "mac-tun" && len(cfg.General.Tun.Inet6Address) == 0 {
			t.Error("核心把虚拟网卡的 IPv6 地址去掉了，IPv6 会直连")
		}
	}
}

// Mac 上少了哪一项都会漏：IPv6 直连，或者 DNS 发给路由器。
func TestMacNoLeak(t *testing.T) {
	var c struct {
		IPv6 bool `json:"ipv6"`
		DNS  struct {
			IPv6 bool `json:"ipv6"`
		} `json:"dns"`
		Tun struct {
			Device string   `json:"device"`
			Inet6  []string `json:"inet6-address"`
			DNS    string   `json:"dns-mode"`
		} `json:"tun"`
		Rules []string `json:"rules"`
	}
	if err := json.Unmarshal(sample("darwin", true, true), &c); err != nil {
		t.Fatal(err)
	}
	n := len(c.Rules)
	if !c.IPv6 || c.DNS.IPv6 || c.Tun.Device != "utun20" || len(c.Tun.Inet6) == 0 || c.Tun.DNS != "hijack" {
		t.Errorf("少了防泄漏的设置：%+v", c)
	}
	if c.Rules[n-3] != "IP-CIDR6,::/0,REJECT,no-resolve" || c.Rules[n-2] != "MATCH,"+groupExit || c.Rules[n-1] != "MATCH,REJECT" {
		t.Errorf("规则的次序不对：%v", c.Rules[n-3:])
	}
	if len(rules) != n-1 {
		t.Error("改到了 Windows 用的规则")
	}
}

func TestNetworkSetup(t *testing.T) {
	list := macServices("An asterisk (*) denotes that a network service is disabled.\nWi-Fi\n*Bluetooth PAN\nUSB 10/100 LAN\n")
	if len(list) != 2 || list[0] != "Wi-Fi" || list[1] != "USB 10/100 LAN" {
		t.Errorf("网络服务读错了：%q", list)
	}
	got := macProxyOf("Enabled: Yes\nServer: 127.0.0.1\nPort: 7890\nAuthenticated Proxy Enabled: 0\n")
	if !got.On || got.Server != "127.0.0.1" || got.Port != "7890" || !got.ours(7890) || got.ours(7892) {
		t.Errorf("代理读错了：%+v", got)
	}
	if off := macProxyOf("Enabled: No\nServer: \nPort: 0\nAuthenticated Proxy Enabled: 0\n"); off.On || off.Server != "" {
		t.Errorf("没设代理时读错了：%+v", off)
	}
	auto := macAutoOf("URL: http://a.example/p.pac\nEnabled: Yes\n")
	if !auto.On || auto.Server != "http://a.example/p.pac" {
		t.Errorf("自动代理读错了：%+v", auto)
	}
	if none := macAutoOf("URL: (null)\nEnabled: No\n"); none.On || none.Server != "" {
		t.Errorf("没设自动代理时读错了：%+v", none)
	}
	if r := macRoute("   route to: 1.1.1.1\ndestination: default\n  interface: utun4\n      flags: <UP,DONE>\n"); r != "utun4" {
		t.Errorf("路由读错了：%q", r)
	}
	if n := freeUtun([]string{"utun0", "utun20", "utun21", "en0"}); n != "utun22" {
		t.Errorf("挑的网卡名不对：%q", n)
	}
}
