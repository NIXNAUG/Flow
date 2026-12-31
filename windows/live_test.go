package main

import (
	"encoding/json"
	"fmt"
	"io"
	"math/rand/v2"
	"net"
	"net/http"
	"net/http/httptest"
	"net/url"
	"os"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/metacubex/mihomo/log"
)

// 真的核心，本机的假节点、假静态 IP、假网站。按真实时间测各种断线和换配置的情况，不连外网，不开虚拟网卡。

const site = "http://203.0.113.9/"

type socks struct {
	port  int
	dead  atomic.Bool   // 不通：接了连接但一直不回话
	slow  *atomic.Int64 // 每次连接多等多久，测的中途可以改
	lag   atomic.Int64  // 每次回话多等多久，测速的数字会跟着变大
	next  func(target string) string
	mu    sync.Mutex
	conns map[net.Conn]bool
}

func startSocks(t *testing.T, next func(string) string) *socks {
	l, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	s := &socks{port: l.Addr().(*net.TCPAddr).Port, next: next, conns: map[net.Conn]bool{}}
	t.Cleanup(func() { _ = l.Close(); s.cut() })
	go func() {
		for {
			c, err := l.Accept()
			if err != nil {
				return
			}
			s.mu.Lock()
			s.conns[c] = true
			s.mu.Unlock()
			go s.serve(c)
		}
	}()
	return s
}

func (s *socks) cut() {
	s.mu.Lock()
	defer s.mu.Unlock()
	for c := range s.conns {
		_ = c.Close()
	}
	s.conns = map[net.Conn]bool{}
}

func (s *socks) kill() { s.dead.Store(true); s.cut() }

func (s *socks) serve(c net.Conn) {
	defer c.Close()
	if s.dead.Load() {
		_, _ = io.Copy(io.Discard, c)
		return
	}
	b := make([]byte, 262)
	read := func(n int) bool { _, err := io.ReadFull(c, b[:n]); return err == nil }
	if !read(2) || !read(int(b[1])) {
		return
	}
	_, _ = c.Write([]byte{5, 0})
	if !read(4) {
		return
	}
	host := ""
	switch b[3] {
	case 1:
		if !read(4) {
			return
		}
		host = net.IP(b[:4]).String()
	case 3:
		if !read(1) || !read(int(b[0])) {
			return
		}
		host = string(b[:b[0]])
		if i := strings.IndexByte(host, 0); i >= 0 {
			host = host[:i]
		}
	default:
		return
	}
	if !read(2) {
		return
	}
	to, err := net.DialTimeout("tcp", s.next(net.JoinHostPort(host, strconv.Itoa(int(b[0])<<8|int(b[1])))), time.Second)
	if err != nil {
		_, _ = c.Write([]byte{5, 5, 0, 1, 0, 0, 0, 0, 0, 0})
		return
	}
	defer to.Close()
	_, _ = c.Write([]byte{5, 0, 0, 1, 0, 0, 0, 0, 0, 0})
	go func() { _, _ = io.Copy(to, c); _ = to.Close() }()
	data := make([]byte, 32<<10)
	for {
		n, err := to.Read(data)
		time.Sleep(time.Duration(s.lag.Load()))
		if _, bad := c.Write(data[:n]); err != nil || bad != nil {
			return
		}
	}
}

type world struct {
	t      *testing.T
	exit   *socks
	nodes  map[string]*socks
	list   []node
	direct atomic.Int32 // 核心想直连几次
	good   atomic.Int32
	fail   atomic.Int32
	leaked atomic.Int32 // 从节点直接出去几次
	stop   atomic.Bool
	web    string
}

var looping sync.Once

// coreHome 核心的缓存文件一直开着，删不掉，所以整个测试共用一个目录。
var coreHome = sync.OnceFunc(func() { dir, _ := os.MkdirTemp("", "flow-core"); setHome(dir) })

func newWorld(t *testing.T, good, dead int) *world {
	w := &world{t: t, nodes: map[string]*socks{}}
	web := httptest.NewServer(http.HandlerFunc(func(o http.ResponseWriter, _ *http.Request) { o.WriteHeader(204) }))
	t.Cleanup(web.Close)
	w.web = web.Listener.Addr().String()
	testURL = "http://203.0.113.8/generate_204"
	ipSites = nil
	setProxy, undoProxy = func(int, bool) error { return nil }, func() {}
	// 只有静态 IP 知道假网站在哪。
	w.exit = startSocks(t, func(string) string { return web.Listener.Addr().String() })
	for i := range dead {
		w.add("坏"+strconv.Itoa(i), 0).kill()
	}
	for i := range good {
		w.add("好"+strconv.Itoa(i), time.Duration(5+25*i)*time.Millisecond)
	}
	prefs, saved = settings{Style: "{}"}, nil
	if err := openStore(t.TempDir()); err != nil {
		t.Fatal(err)
	}
	coreHome()
	firstPort = 20000 + rand.IntN(10000)*2
	setExit(node{"type": "socks5", "server": "127.0.0.1", "port": w.exit.port})
	w.save(w.list)
	looping.Do(func() { watchLog(func(string) {}); go engine.loop() })
	sub := log.Subscribe()
	go func() {
		for line := range sub {
			if strings.Contains(line.Payload, "dial DIRECT") {
				w.direct.Add(1)
			}
		}
	}()
	t.Cleanup(func() {
		w.stop.Store(true)
		if engine.isActive() {
			engine.toggle()
		}
		if w.until(5*time.Second, func() bool { return !engine.isActive() }) < 0 {
			t.Error("停不下来")
		}
		log.UnSubscribe(sub)
		engine.use(nil)
	})
	return w
}

func (w *world) add(name string, slow time.Duration) *socks {
	slowly := new(atomic.Int64)
	slowly.Store(int64(slow))
	s := startSocks(w.t, func(target string) string {
		time.Sleep(time.Duration(slowly.Load()))
		switch target {
		case "203.0.113.8:80":
			return w.web // 测速用的，节点自己也能到
		case "203.0.113.9:80":
			w.leaked.Add(1) // 应用的流量绕过了静态 IP
			return "127.0.0.1:1"
		}
		return target
	})
	s.slow = slowly
	w.nodes[name] = s
	w.list = append(w.list, node{"name": name, "type": "socks5", "server": "127.0.0.1", "port": s.port})
	return s
}

func (w *world) save(nodes []node) {
	raw, _ := json.Marshal(nodes)
	if err := writeFile(nodesFile("a"), raw); err != nil {
		w.t.Fatal(err)
	}
	if findProfile("a") == nil {
		_ = saveProfile(profile{ID: "a", Name: "示例"}, nil)
	}
}

func (w *world) until(limit time.Duration, ok func() bool) time.Duration {
	from := time.Now()
	for !ok() {
		if time.Since(from) > limit {
			return -1
		}
		time.Sleep(10 * time.Millisecond)
	}
	return time.Since(from)
}

func (w *world) within(what string, limit time.Duration, ok func() bool) {
	w.t.Helper()
	took := w.until(limit+20*time.Second, ok)
	w.t.Logf("%s：%.1f 秒", what, took.Seconds())
	if took < 0 || took > limit {
		w.t.Errorf("%s：太久了，应该在 %v 以内", what, limit)
	}
}

func running() bool   { return engine.isRunning() }
func broken() bool    { return engine.is(func() bool { return engine.broken }) }
func problem() string { e := engine; e.mu.Lock(); defer e.mu.Unlock(); return e.problem }
func chosen() string  { e := engine; e.mu.Lock(); defer e.mu.Unlock(); return e.picked }
func settled() bool {
	return !engine.unfinished() && !engine.is(func() bool { return engine.busy || engine.quiet })
}
func exitNow() string {
	if s := selectable(groupExit); s != nil {
		if g, ok := s.(interface{ Now() string }); ok {
			return g.Now()
		}
	}
	return ""
}

func (w *world) connect(limit time.Duration) {
	w.t.Helper()
	engine.toggle()
	w.within("点启动到连上", limit, running)
	at, _ := url.Parse(fmt.Sprintf("http://127.0.0.1:%d", engine.currentPort()))
	go func() {
		for !w.stop.Load() {
			go func() {
				c := &http.Client{Transport: &http.Transport{Proxy: http.ProxyURL(at), DisableKeepAlives: true}, Timeout: 8 * time.Second}
				if r, err := c.Get(site); err == nil && r.StatusCode == 204 {
					w.good.Add(1)
					_ = r.Body.Close()
				} else {
					if err == nil {
						_ = r.Body.Close()
					}
					w.fail.Add(1)
				}
			}()
			time.Sleep(200 * time.Millisecond)
		}
	}()
}

func (w *world) noDirect() {
	w.t.Helper()
	w.t.Logf("访问成功 %d 次，被拦住 %d 次，直连 %d 次，绕过静态 IP %d 次", w.good.Load(), w.fail.Load(), w.direct.Load(), w.leaked.Load())
	if w.direct.Load()+w.leaked.Load() > 0 {
		w.t.Error("有流量想直连")
	}
}

func TestLiveExitDrops(t *testing.T) {
	w := newWorld(t, 3, 30)
	w.connect(4 * time.Second)
	w.within("后台补测完", 15*time.Second, settled)
	if engine.via() != "好0" || engine.find("坏3").delay.Load() != failed {
		t.Errorf("用的是 %q", engine.via())
	}
	w.exit.kill()
	w.within("静态 IP 断开到显示中断", 20*time.Second, broken)
	before := w.good.Load()
	w.until(12*time.Second, func() bool {
		return strings.Contains(problem(), "静态 IP") || strings.Contains(problem(), "都不通")
	})
	if !strings.Contains(problem(), "连不上静态 IP") {
		t.Error("原因不对：" + problem())
	}
	if w.good.Load() != before {
		t.Error("断开以后还有访问成功")
	}
	w.exit.dead.Store(false)
	w.within("静态 IP 恢复到显示恢复", 25*time.Second, func() bool { return !broken() })
	time.Sleep(time.Second)
	if w.good.Load() == before {
		t.Error("恢复以后还是访问不了")
	}
	w.noDirect()
}

func TestLiveNodeDrops(t *testing.T) {
	w := newWorld(t, 3, 10)
	w.connect(4 * time.Second)
	w.until(15*time.Second, settled)
	w.nodes["好0"].kill()
	w.within("用着的节点断了，换到别的", 15*time.Second, func() bool { return engine.via() == "好1" || engine.via() == "好2" })
	time.Sleep(time.Second)
	if broken() {
		t.Error("误报中断：" + problem())
	}
	w.noDirect()
}

// 差不多快的不来回换，明显更快的才换。
func TestLiveTolerance(t *testing.T) {
	w := newWorld(t, 2, 0)
	w.connect(4 * time.Second)
	w.until(15*time.Second, settled)
	// 单位是毫秒。
	retest := func(first, second int64) {
		w.nodes["好0"].lag.Store(first * int64(time.Millisecond))
		w.nodes["好1"].lag.Store(second * int64(time.Millisecond))
		engine.test(true)
		t.Logf("好0 %d 毫秒，好1 %d 毫秒，在用 %s", engine.find("好0").delay.Load(), engine.find("好1").delay.Load(), engine.via())
	}
	if retest(25, 0); lowestOf(engine.list()).name != "好1" {
		t.Fatal("没造出好1 快一点点的情况")
	} else if engine.via() != "好0" {
		t.Error("只快一点点就换了")
	}
	// 重新下发配置也不换。
	engine.post(func() { engine.reload(false) })
	time.Sleep(500 * time.Millisecond)
	w.until(5*time.Second, settled)
	if engine.via() != "好0" {
		t.Error("重新下发以后换了")
	}
	if retest(300, 0); engine.via() != "好1" {
		t.Error("明显更快的也没有换")
	}
	if retest(0, 25); engine.via() != "好1" {
		t.Error("换过去以后又因为快一点点换回来了")
	}
	w.noDirect()
}

// 线路慢但还通：不能显示中断，也不能取消拦截。
func TestLiveSlowLine(t *testing.T) {
	w := newWorld(t, 1, 3)
	w.connect(4 * time.Second)
	w.until(15*time.Second, settled)
	w.nodes["好0"].slow.Store(int64(3500 * time.Millisecond))
	go engine.suspect()
	if w.until(14*time.Second, broken) >= 0 {
		t.Error("只是慢，却显示中断了：" + problem())
	}
	w.noDirect()
}

func TestLiveBadProfile(t *testing.T) {
	w := newWorld(t, 3, 3)
	w.connect(4 * time.Second)
	w.until(15*time.Second, settled)
	bad := append([]node{}, w.list...)
	for name := range builtIn {
		bad = append(bad, fake(name, ""))
	}
	w.add("两级", 0)
	two := w.list[len(w.list)-1]
	two["dialer-proxy"] = "好0"
	w.save(append(bad, fake("甲", "乙"), fake("乙", "甲"), two))
	switched()
	w.within("换上新订阅", 10*time.Second, func() bool { p := engine.find("两级"); return p != nil && p.delay.Load() > 0 })
	if !running() || broken() || engine.find("DIRECT") != nil {
		t.Error("应该还在运行，而且没有 DIRECT 这个节点")
	}
	// 静态 IP 读不出来：接着用原来的。
	said()
	edit(func(s *settings) { s.Exit = json.RawMessage(`"坏的"`) })
	engine.post(func() { engine.reload(false) })
	time.Sleep(500 * time.Millisecond)
	before := w.good.Load()
	time.Sleep(1500 * time.Millisecond)
	if said := strings.Join(said(), ""); !running() || !strings.Contains(said, "还在用原来的") || w.good.Load() == before {
		t.Errorf("没有接着用原来的配置：%q", said)
	}
	w.noDirect()
}

func TestLivePickWhileTesting(t *testing.T) {
	w := newWorld(t, 3, 30)
	w.connect(4 * time.Second)
	w.until(15*time.Second, settled)
	go engine.test(false)
	time.Sleep(700 * time.Millisecond)
	if !engine.is(func() bool { return engine.busy }) {
		t.Error("应该正在测")
	}
	answer("pick", []json.RawMessage{json.RawMessage(`"好2"`)})
	w.within("测速时换节点", time.Second, func() bool { return exitNow() == copyPrefix+"好2" })
	engine.changed()
	answer("pick", []json.RawMessage{json.RawMessage(`"好1"`)})
	time.Sleep(3 * time.Second)
	if exitNow() != copyPrefix+"好1" || chosen() != "好1" {
		t.Errorf("换配置时选的节点丢了，现在是 %q", exitNow())
	}
	// 固定的断了：显示中断，不偷偷换别的。
	w.until(15*time.Second, settled)
	w.nodes["好1"].kill()
	w.within("固定的节点断了", 20*time.Second, broken)
	if !strings.Contains(problem(), "好1") || exitNow() != copyPrefix+"好1" {
		t.Error(problem())
	}
	answer("pick", []json.RawMessage{json.RawMessage(`""`)})
	w.within("改回自动", time.Second, func() bool { return !broken() })
	w.noDirect()
}

func TestLiveAllDead(t *testing.T) {
	w := newWorld(t, 0, 33)
	engine.toggle()
	w.within("全部不通时给出原因", 25*time.Second, func() bool { return !engine.isActive() })
	if running() || !strings.Contains(problem(), "机场节点都不通") {
		t.Error(problem())
	}
	// 配对时点停止。
	engine.toggle()
	time.Sleep(time.Second)
	engine.toggle()
	w.within("配对时停止", 500*time.Millisecond, func() bool { return !engine.isActive() })
	time.Sleep(3 * time.Second)
	if engine.isActive() || problem() != "" {
		t.Error("停止以后又动了：" + problem())
	}
}

// 测的时候端口被别的程序占了：换一个，不能把流量送到别人那里。
func TestLivePortTaken(t *testing.T) {
	w := newWorld(t, 2, 0)
	want := firstPort
	engine.toggle()
	w.until(2*time.Second, func() bool { p := engine.find("好0"); return p != nil && p.delay.Load() != untested })
	l, err := net.Listen("tcp", "127.0.0.1:"+strconv.Itoa(want))
	if err != nil {
		t.Fatal(err)
	}
	defer l.Close()
	w.within("端口被占后连上", 5*time.Second, running)
	if engine.currentPort() == want {
		t.Error("还在用被占的端口")
	}
}

func TestServe(t *testing.T) {
	newWorld(t, 1, 0)
	at, err := serve()
	if err != nil {
		t.Fatal(err)
	}
	page := func() string {
		r, err := http.Get(at)
		if err != nil {
			t.Fatal(err)
		}
		defer r.Body.Close()
		b, _ := io.ReadAll(r.Body)
		return string(b)
	}
	edit(func(s *settings) { s.Theme = "light" })
	if strings.Contains(page(), `<html lang="zh-CN" class="dark">`) || !strings.Contains(page(), "bridge.js") {
		t.Error("浅色的页面不对")
	}
	edit(func(s *settings) { s.Theme = "dark" })
	if !strings.Contains(page(), `<html lang="zh-CN" class="dark">`) {
		t.Error("深色时第一眼应该就是深色")
	}
	var got map[string]any
	if json.Unmarshal([]byte(answer("state", nil)), &got) != nil || got["quiet"] == nil || got["exposed"] == nil || got["ver"] != version {
		t.Errorf("状态不全：%v", got)
	}
	if !strings.Contains(answer("licenses", nil), "jsQR") {
		t.Error("看不到第三方许可")
	}
}
