package main

import (
	"os"
	"path/filepath"
	"testing"
	"time"

	"github.com/metacubex/mihomo/hub/executor"
)

func fake(name, via string) node {
	n := node{"name": name, "type": "socks5", "server": "127.0.0.1", "port": 1080}
	if via != "" {
		n["dialer-proxy"] = via
	}
	return n
}

func TestCleanNodes(t *testing.T) {
	raw := []node{fake("甲", "乙"), fake("乙", "甲"), fake("自己", "自己"), fake("通向圈", "甲"), fake("入口", ""), fake("两级", "入口"), fake("没有的", "不存在"), {"name": "数字", "type": "socks5", "server": "127.0.0.1", "port": 1, "dialer-proxy": 5}}
	for name := range builtIn {
		raw = append(raw, fake(name, ""))
	}
	want := map[string]string{"甲": "", "乙": "", "自己": "", "通向圈": "甲", "入口": "", "两级": "入口", "没有的": "", "数字": ""}
	got := cleanNodes(raw)
	if len(got) != len(want) {
		t.Fatalf("剩下 %d 个，应该是 %d 个", len(got), len(want))
	}
	for _, n := range got {
		if via, ok := want[str(n, "name")]; !ok || str(n, "dialer-proxy") != via {
			t.Errorf("%v 的 dialer-proxy 是 %v，应该是 %q", n["name"], n["dialer-proxy"], via)
		}
	}
	coreHome()
	for _, exit := range []node{nil, {"type": "socks5", "server": "127.0.0.1", "port": 1081}} {
		data, err := chain{exit: exit, port: 7890}.build(got)
		if err != nil {
			t.Fatal(err)
		}
		if _, err = executor.ParseWithBytes(data); err != nil {
			t.Errorf("核心不接受：%v", err)
		}
	}
}

// 不过滤的话核心确实会拒绝，免得上面的测试白测。
func TestCoreRejects(t *testing.T) {
	coreHome()
	for name, nodes := range map[string][]node{"重名": {fake("DIRECT", "")}, "绕圈": {fake("甲", "乙"), fake("乙", "甲")}} {
		data, _ := chain{port: 7890}.build(nodes)
		if _, err := executor.ParseWithBytes(data); err == nil {
			t.Errorf("%s：核心居然接受了", name)
		}
	}
}

func TestStore(t *testing.T) {
	first := prefs
	good := []byte(`{"lang":"zh","tun":true,"exit":{"type":"socks5","server":"203.0.113.42","port":443},"node":"甲","profiles":[]}`)
	zeros := make([]byte, 300)
	for name, c := range map[string]struct {
		main, backup []byte
		exit, broken bool
	}{
		"旧版的文件": {good, nil, true, false},
		"第一次打开": {nil, nil, false, false},
		"空文件":   {[]byte{}, good, true, false},
		"全是 0":  {zeros, good, true, false},
		"半截":    {good[:60], good, true, false},
		"主文件没了": {nil, good, true, false},
		"备份也坏":  {zeros, good[:60], false, true},
		"没有备份":  {[]byte{}, nil, false, true},
		"内容是空值": {[]byte("null"), good, true, false},
	} {
		t.Run(name, func(t *testing.T) {
			prefs, saved = first, nil
			said()
			dir := t.TempDir()
			for file, data := range map[string][]byte{"settings.json": c.main, "settings.json.bak": c.backup} {
				if data != nil {
					if err := os.WriteFile(filepath.Join(dir, file), data, 0o600); err != nil {
						t.Fatal(err)
					}
				}
			}
			if err := openStore(dir); err != nil {
				t.Fatal(err)
			}
			exit, err := exitNode()
			if (exit != nil) != c.exit || (err != nil) != c.broken {
				t.Errorf("静态 IP %v，错误 %v", exit != nil, err)
			}
			if damaged := c.main != nil && name != "旧版的文件" || name == "主文件没了"; damaged != (len(said()) > 0) {
				t.Error("该提示的没提示，或者不该提示的提示了")
			}
			// 存一次再读，还能读出来。
			edit(func(s *settings) { s.Theme = "dark" })
			prefs = first
			if err := openStore(dir); err != nil || prefs.Theme != "dark" {
				t.Errorf("存了读不回来：%v", err)
			}
			if _, again := exitNode(); (again != nil) != c.broken {
				t.Error("重新打开以后，静态 IP 的状态变了")
			}
		})
	}
	prefs, saved = first, nil
}

func TestPrefer(t *testing.T) {
	mk := func(name string, delay int32) *pair { p := &pair{name: name}; p.set(delay); return p }
	a, b, dead := mk("a", 100), mk("b", 51), mk("dead", failed)
	list := []*pair{dead, a, b}
	is := func(now, want string) {
		t.Helper()
		if got := prefer(list, now); got == nil || got.name != want {
			t.Errorf("在用 %q，应该选 %s，选了 %v", now, want, got)
		}
	}
	is("a", "a") // 只快 49
	is("", "b")  // 刚启动：直接用最低的
	is("dead", "b")
	is("没有", "b")
	b.set(50) // 快了 50
	is("a", "b")
	b.set(99)
	a.doubt.Store(true) // 在用的这个不确定还通不通
	is("a", "b")
	if prefer([]*pair{dead}, "dead") != nil {
		t.Error("没有能用的")
	}
}

func TestAlarm(t *testing.T) {
	var a alarm
	a.reset()
	at := time.Now()
	hit := func(after time.Duration) bool { return a.failed(at.Add(after)) }
	if hit(0) || hit(time.Second) || !hit(2*time.Second) {
		t.Error("第三次才该报")
	}
	a.fine()
	for i := range 14 {
		if hit(time.Duration(3+i)*time.Second - time.Millisecond) {
			t.Error("报过以后太快又报了")
		}
	}
	if !hit(18 * time.Second) {
		t.Error("隔够了应该再报")
	}
}

// README 里写的协议都要能用，免得编译参数去掉了不该去的。
func TestProtocols(t *testing.T) {
	coreHome()
	const id, key = "b831381d-6324-4d53-ad4f-8cda48b30811", "eCtXsJZ27+4PbhDkHnB923tkUn2Gj59wZw5wFA75MnU="
	for kind, more := range map[string]node{
		"ss": {"cipher": "aes-128-gcm", "password": "x"}, "ssr": {"cipher": "aes-256-cfb", "password": "x", "obfs": "plain", "protocol": "origin"},
		"vmess": {"uuid": id, "alterId": 0, "cipher": "auto"}, "vless": {"uuid": id}, "trojan": {"password": "x"},
		"hysteria": {"auth-str": "x", "up": "10", "down": "10"}, "hysteria2": {"password": "x"}, "tuic": {"uuid": id, "password": "x"},
		"anytls": {"password": "x"}, "socks5": {}, "http": {}, "snell": {"psk": "x", "version": 3},
		"wireguard": {"private-key": key, "public-key": key, "ip": "10.0.0.2"},
		"mieru":     {"username": "x", "password": "x", "transport": "TCP"}, "ssh": {"username": "x", "password": "x"},
	} {
		n := node{"name": kind, "type": kind, "server": "203.0.113.1", "port": 443}
		for k, v := range more {
			n[k] = v
		}
		if len(dropInvalid([]node{n})) != 1 {
			t.Errorf("%s 用不了", kind)
		}
	}
}
