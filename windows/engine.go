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
	"slices"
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
	untested  = 0
	measuring = -1
	failed    = -2

	testTimeout = 5 * time.Second
	testThreads = 40
	// 第一轮每个只试一次，最多等 quickTimeout；有一个能用后再等 grace，好挑到更快的。
	quickTimeout = 2500 * time.Millisecond
	grace        = 1500 * time.Millisecond
	// 单独测当前线路最多等多久。慢但还通的线路，不要当成断了。
	lineTimeout = 5 * time.Second
	// 不通以后再过多久还没有能用的，就显示中断：够快测一遍，再仔细测一次。
	silentAfter = 8 * time.Second
	// 连着的时候，别的节点快这么多毫秒以上才换过去，免得差不多快的来回跳。
	tolerance = 50
	// 断了以后隔多久再找一遍。
	retryEvery = 10 * time.Second
	freshEvery = 5 * time.Minute
	askThreads = 8 // 查原因时同时查几个节点
	ipEvery    = 300 * time.Second
)

type pair struct {
	name, kind string
	delay      atomic.Int32
	last       atomic.Int32 // 上次通的时候是多少。都断了以后先测这些，恢复得快
	doubt      atomic.Bool  // 这一轮还没确认它是通的：先不选它，界面上仍是原来的数字
	seen       atomic.Int64 // 在哪一轮测完的
}

func (p *pair) works() bool { return p.delay.Load() > 0 && !p.doubt.Load() }

func (p *pair) set(delay int32) {
	p.delay.Store(delay)
	p.doubt.Store(false)
	if delay > 0 {
		p.last.Store(delay)
	}
}

// core 管核心的启停、测速、选节点。启动、停止、换配置排在 work 里一件一件做；
// 连着的时候测速和换节点不排队，测着也不耽误别的。
//
// 只有用户点停止或退出，才恢复直连。运行中不管哪里出错，都接着用原来的配置，或者挡住流量。
type core struct {
	work chan func()

	mu       sync.Mutex
	running  bool
	starting bool
	broken   bool
	busy     bool // 用户在等结果：启动，或者自己点了测速
	quiet    bool // 正在自动重测或后台补测，界面上不转圈
	chained  bool // 现在下发给核心的配置里有没有静态 IP
	cancel   bool
	tunOn    bool
	port     int
	problem  string
	exposed  string    // 连着，但虚拟网卡没打开，有的程序没走代理
	picked   string    // 核心现在按哪个选择在走，空串是自动
	again    time.Time // 断着的时候，下一次重测的时刻
	reopen   time.Time // 虚拟网卡没打开时，下一次再试的时刻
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

	turn     atomic.Int64 // 第几轮。新的一轮开始、换了配置以后，旧的那轮马上让开，结果也不再算数
	round    sync.Mutex   // 同一时间只测一轮
	applying sync.Mutex   // 换配置和换节点不能同时进行
	changes  atomic.Int32 // 静态 IP 或节点改过几次
	checking atomic.Bool  // 正在单独测当前线路
	hunting  atomic.Int32 // 正在找能用的线路
	alarm    alarm
}

var (
	firstPort = 7890
	errPort   = errors.New("port")
)

type portError int

func (p portError) Error() string {
	return t("本机端口打不开：", "Cannot open local port ") + strconv.Itoa(int(p))
}
func (p portError) Is(target error) bool { return target == errPort }

// 测试时换掉，不动这台电脑的系统代理。
var setProxy, undoProxy = takeSystemProxy, restoreSystemProxy

// 拦住绕过虚拟网卡的连接，见 shield.go。
var setShield, undoShield = raiseShield, dropShield

var engine = &core{work: make(chan func(), 64), port: firstPort, chained: true}

func (e *core) loop() {
	beat := time.NewTicker(time.Second)
	fresh := time.NewTicker(time.Minute)
	network := time.NewTicker(4 * time.Second)
	check := time.NewTicker(30 * time.Second)
	last, clock := networkMark(), time.Now().Round(0)
	for {
		select {
		case job := <-e.work:
			job()
		case <-beat.C:
			// Mac 没有睡眠通知：两次心跳之间隔了很久，就是刚醒来。
			now := time.Now().Round(0)
			if systemName == "darwin" && now.Sub(clock) > 15*time.Second {
				go e.wake()
			}
			clock = now
			if e.is(func() bool { return e.running && e.broken && time.Now().After(e.again) }) && e.hunting.Load() == 0 {
				e.seek()
			}
		case <-fresh.C:
			// 延时会变，隔一阵子重测一遍，有明显更快的就换过去。
			if e.is(func() bool {
				return e.running && !e.broken && !e.busy && !e.quiet && time.Since(e.tested) > freshEvery
			}) {
				go e.test(true)
			}
		case <-check.C:
			if systemName == "darwin" {
				go e.checkup()
			}
		case <-network.C:
			// 虚拟网卡被别的程序或系统关掉了：重新打开。打不开就先用系统代理顶着，隔一阵再试。
			gone := e.is(func() bool { return e.running && e.tunOn }) && tunGone()
			if gone {
				logLine("window virtual adapter is gone, reopening")
				listener.Cleanup()
				e.set(func() { e.tunOn = false })
			}
			if gone || e.is(func() bool { return e.running && e.exposed != "" && time.Now().After(e.reopen) }) {
				e.reload(false)
			}
			if err := tendShield(); err != nil && e.is(func() bool { return e.running && e.exposed == "" }) {
				logLine("shield " + err.Error())
				e.reload(false)
			}
			// 换了网络、从睡眠里醒来：旧连接都没用了。
			if now := networkMark(); now != last {
				last = now
				if now != "" && e.isRunning() {
					resolver.ResetConnection()
					closeAll()
					e.set(func() { e.ip, e.geo = "", "" })
					e.seek()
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

// whenever 连着的时候不排队，马上做 now；没连着就排队做 later。
func (e *core) whenever(now, later func()) {
	if e.isRunning() {
		go now()
	} else {
		e.post(later)
	}
}

// wake 从睡眠里醒来：旧连接多半已经断了，全部重连再测。
func (e *core) wake() {
	if !e.isRunning() {
		return
	}
	time.Sleep(2 * time.Second)
	resolver.ResetConnection()
	closeAll()
	e.seek()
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
	changes := int32(0)
	for {
		changes = e.changes.Load()
		// 先不接管流量，测通了再打开虚拟网卡。
		if _, err := e.configure(false, false); err != nil {
			return err
		}
		need := e.pinned()
		found, why := e.hunt(need, false)
		if e.cancelled() {
			return errors.New("cancelled")
		}
		if found == none {
			if need != "" {
				return errors.New(t("你固定的节点「"+need+"」不通。可以换一个，或改回自动择优", "Pinned node \""+need+"\" is unreachable. Pick another or switch back to Auto"))
			}
			return errors.New(why)
		}
		if found == some {
			break
		}
		// 测的时候换了静态 IP 或节点，重新来。
	}
	_, err = e.configure(true, get().Tun)
	for try := 0; errors.Is(err, errPort) && try < 3; try++ {
		// 测的这一会儿，端口被别的程序占了：换一个。
		if port, err = freePort(); err != nil {
			return err
		}
		e.set(func() { e.port = port })
		_, err = e.configure(true, get().Tun)
	}
	if err != nil {
		return err
	}
	e.set(func() {
		e.running, e.broken, e.problem, e.exposed, e.since = true, false, "", "", time.Now()
		e.ip, e.geo, e.ipFailed = "", "", false
	})
	e.alarm.reset()
	statistic.DefaultManager.ResetStatistic()
	if changes != e.changes.Load() {
		e.post(func() { e.reload(true) })
	} else if e.is(func() bool { return e.picked != get().Node }) {
		go e.pick()
	}
	e.fill()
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
	e.hurry()
	e.set(func() {
		e.running, e.broken, e.tunOn, e.exposed, e.ip, e.geo, e.ipFailed = false, false, false, "", "", "", false
	})
	undoProxy()
	listener.StopListener()
	listener.Cleanup()
	undoShield() // 虚拟网卡关了以后才放开
	closeAll()
	e.idle()
	e.calm()
	debug.FreeOSMemory()
}

// configure 按现在的设置生成配置，核心能接受才换上。listen 是要不要开端口和虚拟网卡。
// 返回换上了没有：没换上时，正在用的配置一点没动。换上了也可能有错，例如虚拟网卡打不开。
func (e *core) configure(listen, tun bool) (bool, error) {
	nodes := currentNodes()
	if len(nodes) == 0 {
		return false, errors.New(t("还没有机场节点，请先到「配置」里添加", "No proxy nodes yet. Add one in Config first"))
	}
	exit, err := exitNode()
	if err != nil {
		return false, err
	}
	device := tunName
	if listen && tun && !e.is(func() bool { return e.tunOn }) {
		device = pickTun() // 已经开着的不换名字，换了会重开
	}
	data, err := chain{exit: exit, port: e.currentPort(), tun: listen && tun, system: systemName, device: device}.build(nodes)
	if err != nil {
		return false, err
	}
	cfg, err := executor.ParseWithBytes(data)
	if err != nil {
		return false, fmt.Errorf("%s%w", t("核心不接受这份配置：", "The core rejected the config: "), err)
	}

	head := ""
	if exit != nil {
		head = copyPrefix
	}
	fresh, name := e.match(nodes), get().Node
	pick, lowest := groupAuto, ""
	for _, p := range fresh {
		if p.name == name {
			pick = head + name
		}
	}
	// 重新下发后核心会忘掉测过的延时，把该用的那个一起告诉它。
	if best := prefer(fresh, e.current()); best != nil {
		lowest = head + best.name
	}
	e.hurry()
	e.applying.Lock()
	executor.ApplyConfig(cfg, true)
	force(groupExit, pick)
	force(groupAuto, lowest)
	e.use(fresh)
	e.set(func() { e.chained, e.picked = exit != nil, name })
	e.applying.Unlock()
	// 正好在换的时候又选了别的：按最新的再设一次。
	if get().Node != name {
		e.selectExit()
	}
	if !listen {
		return true, nil
	}

	tunName = device
	listen2(cfg)
	// 只看能不能连上不够：占着这个端口的可能是别的代理软件，流量就送错地方了。
	if listener.GetPorts().MixedPort != e.currentPort() || !listening(e.currentPort()) {
		return true, portError(e.currentPort())
	}
	if tun && !listener.GetTunConf().Enable {
		return true, errors.New(tunHelp())
	}
	if tun {
		if err := setShield(device); err != nil {
			return true, err
		}
	} else {
		undoShield()
	}
	e.set(func() { e.tunOn = tun })
	// 开虚拟网卡时关掉系统代理，免得浏览器还走别的代理软件；不开时改成走 Flow。
	if err := setProxy(e.currentPort(), !tun); err != nil {
		return true, fmt.Errorf("%s%w", t("系统代理没设上：", "Could not set the system proxy: "), err)
	}
	return true, nil
}

func force(group, name string) {
	if s := selectable(group); s != nil && name != "" {
		s.ForceSet(name)
	}
}

// idle 停止后下发：没有任何出口。
func (e *core) idle() {
	e.applying.Lock()
	defer e.applying.Unlock()
	if cfg, err := executor.ParseWithBytes(idleConfig()); err == nil {
		executor.ApplyConfig(cfg, true)
	}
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
		if skipAdapter(i.Name) {
			continue
		}
		addresses, _ := i.Addrs()
		for _, a := range addresses {
			if ip, _, err := net.ParseCIDR(a.String()); err == nil && ip.To4() != nil && !ip.IsLinkLocalUnicast() {
				marks = append(marks, i.Name+a.String())
			}
		}
	}
	slices.Sort(marks)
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

// ---------- 日志 ----------

func watchLog(write func(string)) {
	sub := log.Subscribe()
	go func() {
		for line := range sub {
			if line.LogLevel >= log.WARNING && line.LogLevel < log.SILENT {
				write(line.Type() + " " + line.Payload)
				if strings.Contains(line.Payload, "] dial "+groupExit+" ") {
					engine.dialFailed()
				}
			}
		}
	}()
}

func setHome(dir string) {
	C.SetHomeDir(dir)
}
