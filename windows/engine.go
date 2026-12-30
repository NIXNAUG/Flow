package main

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"runtime/debug"
	"sort"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"github.com/metacubex/mihomo/adapter/inbound"
	"github.com/metacubex/mihomo/adapter/outboundgroup"
	"github.com/metacubex/mihomo/component/resolver"
	"github.com/metacubex/mihomo/config"
	C "github.com/metacubex/mihomo/constant"
	"github.com/metacubex/mihomo/hub/executor"
	"github.com/metacubex/mihomo/listener"
	"github.com/metacubex/mihomo/log"
	"github.com/metacubex/mihomo/tunnel"
	"github.com/metacubex/mihomo/tunnel/statistic"
)

const (
	untested = 0
	testing  = -1
	failed   = -2

	firstPort   = 7890
	testTimeout = 5 * time.Second
	testThreads = 16
	retryEvery  = 20 * time.Second
	freshEvery  = 5 * time.Minute
	ipEvery     = 300 * time.Second
)

type pair struct {
	name, kind string
	delay      atomic.Int32
}

// core 管核心的启停、测速、选节点。会改动核心的事都排在 work 里一件一件做。
type core struct {
	work chan func()

	mu       sync.Mutex
	running  bool
	starting bool
	broken   bool
	busy     bool
	chained  bool // 现在下发给核心的配置里有没有静态 IP
	cancel   bool
	tunOn    bool
	port     int
	problem  string
	since    time.Time
	tested   time.Time // 上次全部测完的时刻
	pairs    []*pair

	ip, geo          string
	ipFailed, ipBusy bool
	ipAt             time.Time

	// life 被取消时，正在测的马上停下。
	life  context.Context
	abort context.CancelFunc

	done, version atomic.Int32
}

var engine = &core{work: make(chan func(), 64), port: firstPort, chained: true}

func (e *core) loop() {
	retry := time.NewTicker(retryEvery)
	fresh := time.NewTicker(time.Minute)
	network := time.NewTicker(4 * time.Second)
	last := networkMark()
	for {
		select {
		case job := <-e.work:
			job()
		case <-retry.C:
			if e.is(func() bool { return e.running && e.broken }) {
				e.test()
			}
		case <-fresh.C:
			// 延时会变，隔一阵子重测一遍，一直用最低的。
			if e.is(func() bool { return e.running && !e.broken && time.Since(e.tested) > freshEvery }) {
				e.test()
			}
		case <-network.C:
			// 虚拟网卡被别的程序或系统关掉了：重新打开，打不开就停下并说明原因。
			if e.is(func() bool { return e.running && e.tunOn }) && tunGone() {
				logLine("window virtual adapter is gone, reopening")
				listener.Cleanup()
				e.reload(false)
			}
			// 换了网络、从睡眠里醒来：旧连接都没用了。
			if now := networkMark(); now != last {
				last = now
				if now != "" && e.isRunning() {
					resolver.ResetConnection()
					closeAll()
					e.set(func() { e.ip, e.geo = "", "" })
					e.test()
				}
			}
		}
	}
}

func (e *core) post(job func()) {
	select {
	case e.work <- job:
	default:
		say(t("正忙，请稍后再试", "Busy, please try again"))
	}
}

func (e *core) set(change func()) {
	e.mu.Lock()
	change()
	e.mu.Unlock()
}

func (e *core) is(check func() bool) bool {
	e.mu.Lock()
	defer e.mu.Unlock()
	return check()
}

func (e *core) isRunning() bool { return e.is(func() bool { return e.running }) }
func (e *core) isActive() bool  { return e.is(func() bool { return e.running || e.starting }) }

// failure 没连上时的原因。
func (e *core) failure() string {
	e.mu.Lock()
	defer e.mu.Unlock()
	if e.running || e.starting {
		return ""
	}
	return e.problem
}

func (e *core) cancelled() bool  { return e.is(func() bool { return e.cancel }) }
func (e *core) currentPort() int { e.mu.Lock(); defer e.mu.Unlock(); return e.port }
func (e *core) list() []*pair    { e.mu.Lock(); defer e.mu.Unlock(); return e.pairs }

// wake 从睡眠里醒来：旧连接多半已经断了，全部重连再测。
func (e *core) wake() {
	if !e.isRunning() {
		return
	}
	time.Sleep(2 * time.Second)
	resolver.ResetConnection()
	closeAll()
	e.test()
}

// ---------- 启动和停止 ----------

// renew 开始新的一轮：清掉上次的取消。拿着 mu 调用。
func (e *core) renew() {
	if e.abort != nil {
		e.abort()
	}
	e.life, e.abort = context.WithCancel(context.Background())
	e.cancel = false
}

func (e *core) toggle() {
	if e.isActive() {
		e.set(func() {
			e.cancel = true
			if e.abort != nil {
				e.abort()
			}
		})
		e.post(e.stop)
		return
	}
	e.set(func() {
		e.starting, e.problem = true, ""
		e.renew()
	})
	e.post(e.start)
}

func (e *core) start() {
	err := e.open()
	if err != nil {
		e.close()
	}
	// 收尾和原因一起报出去，界面不会先闪一下「已停止」。
	e.set(func() {
		e.starting = false
		if err != nil && !e.cancel {
			e.problem = err.Error()
		}
	})
}

func (e *core) open() error {
	if e.cancelled() {
		return errors.New("cancelled")
	}
	if other := otherTun(); other != "" && get().Tun {
		return errors.New(t("另一个代理软件的虚拟网卡（"+other+"）开着，两个会互相冲突。请先把它关掉，再启动",
			"Another proxy app's virtual adapter ("+other+") is active and will conflict. Turn it off first"))
	}
	port, err := freePort()
	if err != nil {
		return err
	}
	e.set(func() { e.port = port })
	// 先不接管流量，测通了再打开虚拟网卡。
	if err := e.configure(false, false); err != nil {
		return err
	}
	good := e.measure()
	if e.cancelled() {
		return errors.New("cancelled")
	}
	if good == 0 {
		return errors.New(e.diagnose())
	}
	if fixed := get().Node; fixed != "" {
		if p := e.find(fixed); p == nil || p.delay.Load() <= 0 {
			return errors.New(t("你固定的节点「"+fixed+"」不通。可以换一个，或改回自动择优", "Pinned node \""+fixed+"\" is unreachable. Pick another or switch back to Auto"))
		}
	}
	if err := e.configure(true, get().Tun); err != nil {
		return err
	}
	e.set(func() {
		e.running, e.broken, e.problem, e.since = true, false, "", time.Now()
		e.ip, e.geo, e.ipFailed = "", "", false
	})
	statistic.DefaultManager.ResetStatistic()
	return nil
}

func (e *core) stop() {
	e.close()
	e.set(func() {
		// 收尾时用户又点了启动：那一次已经排在后面，别把它的状态冲掉。
		if e.cancel {
			e.starting, e.problem = false, ""
		}
	})
}

func (e *core) close() {
	e.set(func() { e.running, e.broken, e.tunOn, e.ip, e.geo, e.ipFailed = false, false, false, "", "", false })
	restoreSystemProxy()
	listener.StopListener()
	listener.Cleanup()
	closeAll()
	_ = apply(idleConfig(), "", "", false)
	debug.FreeOSMemory()
}

// configure 按现在的设置生成配置并下发。listen 是要不要开端口和虚拟网卡。
func (e *core) configure(listen, tun bool) error {
	nodes := currentNodes()
	if len(nodes) == 0 {
		return errors.New(t("还没有机场节点，请先到「配置」里添加", "No proxy nodes yet. Add one in Config first"))
	}
	exit, err := exitNode()
	if err != nil {
		return err
	}
	e.load(nodes)
	e.set(func() { e.chained = exit != nil })
	data, err := chain{exit: exit, port: e.currentPort(), tun: listen && tun}.build(nodes)
	if err != nil {
		return err
	}
	pick, lowest := groupAuto, ""
	if fixed := get().Node; fixed != "" && e.find(fixed) != nil {
		pick = e.target(fixed)
	}
	// 重新下发后核心会忘掉测过的延时，把列表里最低的那个一起告诉它。
	if best := e.best(); best != nil {
		lowest = e.target(best.name)
	}
	if err := apply(data, pick, lowest, listen); err != nil {
		return err
	}
	if !listen {
		return nil
	}
	if !listening(e.currentPort()) {
		return errors.New(t("本机端口打不开：", "Cannot open local port ") + strconv.Itoa(e.currentPort()))
	}
	if tun && !listener.GetTunConf().Enable {
		return errors.New(t("虚拟网卡没有打开。请用管理员身份运行，或看日志 "+logPath(), "The virtual adapter did not start. Run as administrator, or see the log "+logPath()))
	}
	e.set(func() { e.tunOn = tun })
	// 开虚拟网卡时关掉系统代理，免得浏览器还走别的代理软件；不开时改成走 Flow。
	if err := takeSystemProxy(e.currentPort(), !tun); err != nil {
		return fmt.Errorf("%s%w", t("系统代理没设上：", "Could not set the system proxy: "), err)
	}
	return nil
}

var applyMu sync.Mutex

// apply 下发配置。出口、自动择优各用哪个，一起定下来。
func apply(data []byte, pick, lowest string, listen bool) error {
	applyMu.Lock()
	defer applyMu.Unlock()
	cfg, err := executor.ParseWithBytes(data)
	if err != nil {
		return fmt.Errorf("%s%w", t("核心不接受这份配置：", "The core rejected the config: "), err)
	}
	executor.ApplyConfig(cfg, true)
	for group, name := range map[string]string{groupExit: pick, groupAuto: lowest} {
		if s := selectable(group); s != nil && name != "" {
			s.ForceSet(name)
		}
	}
	if listen {
		listen2(cfg)
	}
	return nil
}

func listen2(cfg *config.Config) {
	g := cfg.General
	listener.PatchInboundListeners(cfg.Listeners, tunnel.Tunnel, true)
	listener.SetAllowLan(g.AllowLan)
	inbound.SetSkipAuthPrefixes(g.SkipAuthPrefixes)
	inbound.SetAllowedIPs(g.LanAllowedIPs)
	inbound.SetDisAllowedIPs(g.LanDisAllowedIPs)
	listener.SetBindAddress(g.BindAddress)
	listener.ReCreateMixed(g.MixedPort, tunnel.Tunnel)
	listener.ReCreateTun(g.Tun, tunnel.Tunnel)
	resolver.ResetConnection()
}

func selectable(group string) outboundgroup.SelectAble {
	if p := tunnel.Proxies()[group]; p != nil {
		if s, ok := p.Adapter().(outboundgroup.SelectAble); ok {
			return s
		}
	}
	return nil
}

func closeAll() {
	statistic.DefaultManager.Range(func(c statistic.Tracker) bool {
		_ = c.Close()
		return true
	})
}

// freePort 7890 常被别的代理软件占着，占了就往后找。
func freePort() (int, error) {
	for port := firstPort; port < firstPort+40; port += 2 {
		at := "127.0.0.1:" + strconv.Itoa(port)
		tcp, err := net.Listen("tcp", at)
		if err != nil {
			continue
		}
		udp, err := net.ListenPacket("udp", at)
		_ = tcp.Close()
		if err == nil {
			_ = udp.Close()
			return port, nil
		}
	}
	return 0, errors.New(t("本机端口都被占用了", "No free local port"))
}

func listening(port int) bool {
	for i := 0; i < 20; i++ {
		if c, err := net.DialTimeout("tcp", "127.0.0.1:"+strconv.Itoa(port), time.Second); err == nil {
			_ = c.Close()
			return true
		}
		time.Sleep(100 * time.Millisecond)
	}
	return false
}

// ---------- 测延时、选最低的 ----------

// load 换成新的节点池，还在的节点保留上次结果。
func (e *core) load(nodes []node) {
	e.mu.Lock()
	defer e.mu.Unlock()
	old := map[string]int32{}
	for _, p := range e.pairs {
		if d := p.delay.Load(); d != testing {
			old[p.name] = d
		}
	}
	e.pairs = make([]*pair, 0, len(nodes))
	for _, n := range nodes {
		p := &pair{name: str(n, "name"), kind: str(n, "type")}
		p.delay.Store(old[p.name])
		e.pairs = append(e.pairs, p)
	}
	e.version.Add(1)
}

// target 核心里代表「用这个节点出去」的名字。
func (e *core) target(name string) string {
	if e.is(func() bool { return e.chained }) {
		return copyPrefix + name
	}
	return name
}

func (e *core) find(name string) *pair {
	for _, p := range e.list() {
		if p.name == name {
			return p
		}
	}
	return nil
}

func (e *core) best() *pair {
	var best *pair
	for _, p := range e.list() {
		if d := p.delay.Load(); d > 0 && (best == nil || d < best.delay.Load()) {
			best = p
		}
	}
	return best
}

// measure 全部测一遍，返回能用的数量。节点必须已经下发给核心。
func (e *core) measure() int {
	round := e.list()
	e.done.Store(0)
	for _, p := range round {
		p.delay.Store(testing)
	}
	e.set(func() { e.busy = true })
	e.version.Add(1)
	var wait sync.WaitGroup
	slots := make(chan struct{}, testThreads)
	for _, p := range round {
		wait.Add(1)
		go func(p *pair) {
			defer wait.Done()
			slots <- struct{}{}
			defer func() { <-slots }()
			p.delay.Store(e.probe(e.target(p.name)))
			e.done.Add(1)
			e.version.Add(1)
		}(p)
	}
	wait.Wait()
	good := 0
	for _, p := range round {
		if p.delay.Load() > 0 {
			good++
		}
	}
	e.set(func() { e.busy, e.tested = false, time.Now() })
	e.version.Add(1)
	e.choose()
	return good
}

// choose 让核心用列表里延时最低的那个，界面显示的和实际用的才一致。这个断了，核心会自动换到别的能用的。
func (e *core) choose() {
	if s := selectable(groupAuto); s != nil {
		if best := e.best(); best != nil {
			s.ForceSet(e.target(best.name))
		} else {
			s.ForceSet("")
		}
	}
}

func (e *core) probe(name string) int32 {
	proxy := tunnel.Proxies()[name]
	if proxy == nil {
		return failed
	}
	// 偶尔丢一次包不算失败，再给一次机会。
	for attempt := 0; attempt < 2; attempt++ {
		if e.cancelled() {
			return untested
		}
		e.mu.Lock()
		life := e.life
		e.mu.Unlock()
		ctx, cancel := context.WithTimeout(life, testTimeout)
		delay, err := proxy.URLTest(ctx, testURL, nil)
		cancel()
		if err == nil && delay > 0 {
			return int32(delay)
		}
	}
	return failed
}

// diagnose 一个都不通时，看看是机场的问题还是静态 IP 的问题。
func (e *core) diagnose() string {
	if !e.is(func() bool { return e.chained }) {
		return t("代理节点都不通。请检查网络，或更新配置", "All proxy nodes failed. Check your network or update the profile")
	}
	for i, p := range e.list() {
		if i == 5 || e.cancelled() {
			break
		}
		if e.probe(p.name) > 0 {
			return t("机场节点是通的，但都连不上静态 IP。请检查静态 IP 的类型、地址、端口、用户名和密码，或是否已过期",
				"Proxy nodes work, but none can reach your static IP. Check static IP type, host, port, credentials, or expiration")
		}
	}
	return t("机场节点都不通。请检查网络，或更新订阅", "All proxy nodes failed. Check your network or update the subscription")
}

func pinnedDown(name string) string {
	return t("你固定的节点「"+name+"」断了，正在挡住流量。可以换一个，或改回自动择优",
		"Pinned node \""+name+"\" dropped. Blocking traffic. Pick another or switch back to Auto")
}

// test 重测全部。没在运行时只是看看延时。
func (e *core) test() {
	if !e.isRunning() {
		e.set(e.renew)
		if err := e.configure(false, false); err != nil {
			e.set(func() { e.problem = err.Error() })
			return
		}
	}
	good := e.measure()
	if e.cancelled() {
		return
	}
	if !e.isRunning() {
		why := ""
		if good == 0 {
			why = e.diagnose()
		}
		e.set(func() { e.problem = why })
		_ = apply(idleConfig(), "", "", false)
		return
	}
	fixed := get().Node
	p := e.find(fixed)
	switch {
	case good == 0:
		why := e.diagnose()
		e.set(func() {
			e.broken = true
			e.problem = t("链路断了，正在挡住流量等它恢复。", "Connection dropped. Blocking traffic until it recovers. ") + why
		})
	case p != nil && p.delay.Load() <= 0:
		e.set(func() { e.broken, e.problem = true, pinnedDown(fixed) })
	default:
		e.set(func() {
			if e.broken && e.ipFailed {
				e.ip, e.ipFailed = "", false
			}
			e.broken, e.problem = false, ""
		})
	}
}

func (e *core) testOne(name string) {
	if !e.isRunning() {
		e.set(e.renew)
		if err := e.configure(false, false); err != nil {
			e.set(func() { e.problem = err.Error() })
			return
		}
	}
	p := e.find(name)
	if p == nil {
		return
	}
	p.delay.Store(testing)
	e.version.Add(1)
	p.delay.Store(e.probe(e.target(name)))
	e.version.Add(1)
	e.choose()
	if fixed := get().Node; e.isRunning() && (fixed == name || fixed == "" && p.delay.Load() > 0) {
		e.set(func() {
			e.broken = p.delay.Load() <= 0
			e.problem = ""
			if e.broken {
				e.problem = pinnedDown(name)
			}
		})
	}
	if !e.isRunning() {
		_ = apply(idleConfig(), "", "", false)
	}
}

// pick 换节点：已有的连接断开重连，马上生效。
func (e *core) pick() {
	if !e.isRunning() {
		return
	}
	name, to := get().Node, groupAuto
	if name != "" {
		to = e.target(name)
	}
	if s := selectable(groupExit); s != nil {
		s.ForceSet(to)
	}
	closeAll()
	e.set(func() { e.ip, e.geo, e.ipFailed = "", "", false })
	chosen := e.best()
	if name != "" {
		chosen = e.find(name)
	}
	if chosen != nil && chosen.delay.Load() > 0 {
		e.set(func() { e.broken, e.problem = false, "" })
	}
}

// reload 静态 IP、节点或虚拟网卡变了：运行中先换配置，再重新测。
func (e *core) reload(measure bool) {
	if measure {
		for _, p := range e.list() {
			p.delay.Store(untested)
		}
		e.version.Add(1)
	}
	if e.isRunning() {
		if err := e.configure(true, get().Tun); err != nil {
			e.close()
			e.set(func() { e.problem = err.Error() })
			return
		}
		closeAll()
		e.set(func() { e.ip, e.geo, e.ipFailed = "", "", false })
	}
	if measure {
		e.test()
	}
}

// via 自动择优现在用的是哪个节点。
func (e *core) via() string {
	if p := tunnel.Proxies()[groupAuto]; p != nil {
		if g, ok := p.Adapter().(interface{ Now() string }); ok {
			return strings.TrimPrefix(g.Now(), copyPrefix)
		}
	}
	return ""
}

// ---------- 出口 IP ----------

// 按顺序问，前面的没答上来才问后面的。最后一个只给 IP。
var ipSites = []string{"https://api.ip.sb/geoip", "https://ipwho.is/", "https://ipapi.co/json/", "https://ipinfo.io/json", "https://api.ipify.org"}

// lookUp 查对外 IP 和归属地。quiet 是到点自动刷新：偶尔查不到就留着上次的。
func (e *core) lookUp(quiet bool) {
	if e.is(func() bool { return e.ipBusy || !e.running }) {
		return
	}
	e.set(func() { e.ipBusy = true })
	go func() {
		ip, geo := "", ""
		for _, site := range ipSites {
			if ip, geo = ask(site); ip != "" || !e.isRunning() {
				break
			}
		}
		e.set(func() {
			e.ipBusy, e.ipAt = false, time.Now()
			if !e.running || ip == "" && quiet && e.ip != "" {
				return
			}
			if geo == "" && ip != "" && ip == e.ip {
				geo = e.geo
			}
			e.geo, e.ipFailed = geo, ip == ""
			if e.ip = ip; ip == "" {
				e.ip = t("查不到，点这里重试", "Unavailable, tap to retry")
			}
		})
	}()
}

func ask(site string) (ip, geo string) {
	request, _ := http.NewRequest("GET", site, nil)
	request.Header.Set("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Safari/537.36")
	response, err := client(true, 7*time.Second).Do(request)
	if err != nil {
		return "", ""
	}
	defer response.Body.Close()
	body, _ := io.ReadAll(io.LimitReader(response.Body, 16384))
	text := strings.TrimSpace(string(body))
	if response.StatusCode != 200 {
		return "", ""
	}
	if strings.HasPrefix(text, "{") {
		var found struct {
			IP string `json:"ip"`
		}
		if json.Unmarshal(body, &found) == nil && net.ParseIP(found.IP) != nil {
			return found.IP, text
		}
		return "", ""
	}
	if net.ParseIP(text) != nil {
		return text, ""
	}
	return "", ""
}

// ---------- 网络变化 ----------

func adapters() []net.Interface {
	all, _ := net.Interfaces()
	up := []net.Interface{}
	for _, i := range all {
		if i.Flags&net.FlagUp != 0 && i.Flags&net.FlagLoopback == 0 {
			up = append(up, i)
		}
	}
	return up
}

// networkMark 现在连着的网卡和地址，不含自己的虚拟网卡。
func networkMark() string {
	marks := []string{}
	for _, i := range adapters() {
		if i.Name == tunName {
			continue
		}
		addresses, _ := i.Addrs()
		for _, a := range addresses {
			if ip, _, err := net.ParseCIDR(a.String()); err == nil && ip.To4() != nil && !ip.IsLinkLocalUnicast() {
				marks = append(marks, i.Name+a.String())
			}
		}
	}
	sort.Strings(marks)
	return strings.Join(marks, ",")
}

// tunGone 自己的虚拟网卡不见了。一张网卡都列不出来时不下结论。
func tunGone() bool {
	up := adapters()
	for _, i := range up {
		if i.Name == tunName {
			return false
		}
	}
	return len(up) > 0
}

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

// ---------- 日志 ----------

func watchLog(write func(string)) {
	sub := log.Subscribe()
	go func() {
		for line := range sub {
			if line.LogLevel >= log.WARNING && line.LogLevel < log.SILENT {
				write(line.Type() + " " + line.Payload)
			}
		}
	}()
}

func setHome(dir string) {
	C.SetHomeDir(dir)
}
