package main

import (
	"net"
	"net/netip"
	"syscall"
	"testing"
	"time"
)

// TestWinRules 顺序就是先后：查域名要排在放行局域网前面，最后一条必须是全部拦住。
func TestWinRules(t *testing.T) {
	rules := winRules([]string{"198.51.100.0/24", "192.168.0.0/16", "2001:db8:1::/64", "写错的"})
	want := []winRule{{what: winSelf, allow: true}, {what: winLoopback, allow: true}, {what: winTun, allow: true}, {what: winDHCP, allow: true}, {what: winDNS}, {what: winLan, allow: true}, {what: winAll}}
	if len(rules) != len(want) {
		t.Fatalf("应该有 %d 条，现在 %d 条", len(want), len(rules))
	}
	for i, r := range rules {
		if r.what != want[i].what || r.allow != want[i].allow || (len(r.nets) > 0) != (r.what == winLan) {
			t.Errorf("第 %d 条不对：%+v", i+1, r)
		}
	}
	if n := len(rules[5].nets); n != len(localNets)+2 {
		t.Errorf("局域网应该有 %d 段，现在 %d 段：%v", len(localNets)+2, n, rules[5].nets)
	}
	for _, n := range rules[5].nets {
		if n.Bits() == 0 || n.Contains(netip.MustParseAddr("1.1.1.1")) || n.Contains(netip.MustParseAddr("2606:4700:4700::1111")) {
			t.Error("放行的网段太宽：", n)
		}
	}
}

// TestBypassing 连上时只断开从真实网卡去外网的旧连接。
func TestBypassing(t *testing.T) {
	ours, rules := []netip.Addr{netip.MustParseAddr("198.18.0.1")}, winRules([]string{"198.51.100.0/24"})
	for _, c := range []struct {
		local, remote string
		cut           bool
	}{
		{"192.168.1.5", "1.1.1.1", true},
		{"198.51.100.7", "203.0.113.9", true},
		{"198.18.0.1", "1.1.1.1", false},        // 已经走虚拟网卡
		{"192.168.1.5", "192.168.1.1", false},   // 局域网
		{"198.51.100.7", "198.51.100.9", false}, // 公司内网用公网那样的地址
		{"127.0.0.1", "127.0.0.1", false},
		{"0.0.0.0", "0.0.0.0", false},
	} {
		if got := bypassing(netip.MustParseAddr(c.local), netip.MustParseAddr(c.remote), ours, rules); got != c.cut {
			t.Errorf("%s → %s：应该是 %v，得到 %v", c.local, c.remote, c.cut, got)
		}
	}
}

// 下面几个给两个系统的 TestShieldReal 用。

const (
	outside = "223.5.5.5:443" // 国内外都能直连的公共 DNS
	query   = "\x12\x34\x01\x00\x00\x01\x00\x00\x00\x00\x00\x00\x07example\x03com\x00\x00\x01\x00\x01"
)

func canTCP(control func(string, string, syscall.RawConn) error) bool {
	c, err := (&net.Dialer{Timeout: 4 * time.Second, Control: control}).Dial("tcp4", outside)
	if err == nil {
		_ = c.Close()
	}
	return err == nil
}

func canDNS(server string) bool {
	c, err := net.Dial("udp4", server+":53")
	if err != nil {
		return false
	}
	defer c.Close()
	_ = c.SetDeadline(time.Now().Add(4 * time.Second))
	_, _ = c.Write([]byte(query))
	n, err := c.Read(make([]byte, 512))
	return err == nil && n > 12
}
