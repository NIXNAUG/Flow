package main

import (
	"net"
	"os"
	"os/exec"
	"strings"
	"syscall"
	"testing"
	"time"

	"golang.org/x/sys/unix"
)

// TestShieldRules 规则系统认不认，顺序对不对。只解析，不加载，不用 root。
func TestShieldRules(t *testing.T) {
	text := shieldRules("utun20", []string{"198.51.100.0/24", "2001:db8:1::/64"})
	c := exec.Command("/sbin/pfctl", "-n", "-v", "-o", "none", "-a", shieldAnchor, "-f", "-")
	c.Stdin = strings.NewReader(text)
	data, err := c.CombinedOutput()
	out := string(data)
	if err != nil {
		t.Fatal(err, out)
	}
	at := -1
	for _, want := range []string{
		"pass out quick on lo0 all no state", "pass out quick on utun20 all no state",
		"pass out quick proto tcp all group = 26420 no state", "pass out quick proto udp all group = 26420 no state",
		"block return out quick proto tcp from any to any port = 53", "block return out quick proto udp from any to any port = 53",
		"to 192.168.0.0/16 no state allow-opts", "to 198.51.100.0/24 no state allow-opts", "to 2001:db8:1::/64 no state allow-opts",
		"block return out quick all",
	} {
		i := strings.Index(out, want)
		if i <= at {
			t.Errorf("少了或者顺序不对：%s\n%s", want, out)
		}
		at = max(at, i)
	}
	if !strings.HasSuffix(strings.TrimSpace(out), "block return out quick all") {
		t.Error("最后一条必须是全部拦住")
	}
}

// TestShieldIdle 没开过时，停止和收拾都不碰系统。
func TestShieldIdle(t *testing.T) {
	home = t.TempDir()
	dropShield()
	if err := tendShield(); err != nil {
		t.Fatal(err)
	}
	if err := writeShield(shieldMemo{Boot: "上次开机", Token: "1"}); err != nil {
		t.Fatal(err)
	}
	if _, none := readShield(); !none {
		t.Error("重启电脑以后，旧的记录应该作废")
	}
}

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

// TestShieldReal 真的打开防火墙，看该拦的拦不拦、该放的放不放、停了还不还原。
// 要 root，约 20 秒，期间这台电脑的其他程序上不了网。不用打开 Flow。
func TestShieldReal(t *testing.T) {
	if who := os.Getenv("FLOW_SHIELD_AS"); who != "" {
		if who == "flow" {
			if err := joinGroup(); err != nil {
				t.Fatal(err)
			}
		}
		t.Logf("结果 tcp=%v dns=%v", canTCP(nil), canDNS("223.5.5.5"))
		return
	}
	if os.Geteuid() != 0 {
		t.Skip("要用 root 运行")
	}
	as := func(who string, uid uint32) string {
		c := exec.Command(os.Args[0], "-test.run", "^TestShieldReal$", "-test.v")
		c.Env = append(os.Environ(), "FLOW_SHIELD_AS="+who)
		c.SysProcAttr = &syscall.SysProcAttr{Credential: &syscall.Credential{Uid: uid, Gid: 20, NoSetGroups: true}}
		out, _ := c.CombinedOutput()
		_, rest, _ := strings.Cut(string(out), "结果 ")
		line, _, _ := strings.Cut(rest, "\n")
		return line
	}
	check := func(ok bool, what string) {
		if ok {
			t.Log("正常  " + what)
		} else {
			t.Error("不对  " + what)
		}
	}
	const open, shut = "tcp=true dns=true", "tcp=false dns=false"

	if other := otherTun(); other != "" {
		t.Fatal("有 VPN 或 Flow 开着，先停掉：" + other)
	}
	home = t.TempDir()
	route, _ := exec.Command("/sbin/route", "-n", "get", "1.1.1.1").Output()
	card, router := macRoute(string(route)), field(string(route), "gateway")
	i, err := net.InterfaceByName(card)
	if err != nil {
		t.Fatal("没有联网：", err)
	}
	bound := func(_, _ string, c syscall.RawConn) (err error) {
		_ = c.Control(func(fd uintptr) { err = unix.SetsockoptInt(int(fd), unix.IPPROTO_IP, unix.IP_BOUND_IF, i.Index) })
		return err
	}
	ping := func() bool { return exec.Command("/sbin/ping", "-c", "1", "-t", "3", router).Run() == nil }
	before, hadPing, hadDNS := pfOn(), ping(), canDNS(router)
	check(canTCP(nil) && canTCP(bound), "打开之前能联网")
	old, err := net.Dial("tcp4", outside)
	if err != nil {
		t.Fatal(err)
	}
	defer old.Close()

	t.Cleanup(dropShield)
	if err = raiseShield("utun99"); err != nil {
		t.Fatal("防火墙打不开：", err)
	}
	// 旧连接：再发数据就应该被断开。
	_ = old.SetDeadline(time.Now().Add(5 * time.Second))
	_, _ = old.Write([]byte("GET / HTTP/1.0\r\n\r\n"))
	n, err := old.Read(make([]byte, 64))
	check(n == 0 && err != nil, "打开之前就连着的，被断开")
	if err != nil {
		t.Log("      ", err)
	}
	check(!canTCP(nil), "root 的其他程序被拦住")
	check(!canTCP(bound), "指定真实网卡的被拦住")
	check(as("other", 501) == shut, "普通用户的程序被拦住")
	got := as("flow", 0)
	check(got == open, "Flow 自己的连接放行："+got)
	if hadPing {
		check(ping(), "局域网还能访问")
	}
	if hadDNS {
		check(!canDNS(router), "从路由器查域名被拦住")
	}

	_, _ = pfctl("", "-a", shieldAnchor, "-F", "rules")
	check(canTCP(nil), "（规则被别的程序清掉了）")
	shield.checked = time.Time{}
	check(tendShield() == nil && !canTCP(nil), "规则没了会自己补上")

	// 后台进程意外退出：内存里的都没了，规则还在。
	shield.device, shield.rules = "", ""
	check(!canTCP(nil), "后台进程意外退出后，仍然拦着")
	dropShield()
	check(canTCP(nil) && canTCP(bound) && canDNS("223.5.5.5"), "停止以后能正常上网")
	check(pfOn() == before, "系统防火墙的开关还原了")
	left, _ := pfctl("", "-a", shieldAnchor, "-s", "rules")
	check(!strings.Contains(left, "block") && !exists(shieldFile()), "没有留下规则")
}
