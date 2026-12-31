package main

import (
	"context"
	"slices"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"github.com/metacubex/mihomo/tunnel"
)

// 测延时、选最低的、发现断线和恢复。和安卓版的 Pairing.java、ProxyService.java 保持一致。

// ---------- 节点池 ----------

// match 按新的节点池列一份，还在的节点保留上次结果。先不换上，等核心接受了新配置再用 use。
func (e *core) match(nodes []node) []*pair {
	old := map[string]*pair{}
	for _, p := range e.list() {
		old[p.name] = p
	}
	fresh := make([]*pair, 0, len(nodes))
	for _, n := range nodes {
		p := &pair{name: str(n, "name"), kind: str(n, "type")}
		if known := old[p.name]; known != nil {
			p.delay.Store(known.delay.Load())
			p.last.Store(known.last.Load())
			p.doubt.Store(known.doubt.Load())
		}
		fresh = append(fresh, p)
	}
	return fresh
}

func (e *core) use(fresh []*pair) {
	e.set(func() { e.pairs = fresh })
	e.version.Add(1)
}

// hurry 正在测的那轮马上停下：要换配置，或者要停止。
func (e *core) hurry() { e.turn.Add(1) }

// forget 静态 IP 或节点变了，以前的结果作废。
func (e *core) forget() {
	e.hurry()
	for _, p := range e.list() {
		p.delay.Store(untested)
		p.last.Store(0)
		p.doubt.Store(false)
	}
	e.version.Add(1)
}

// calm 没测完、以后也不测了的，不要一直转圈。
func (e *core) calm() {
	for _, p := range e.list() {
		p.delay.CompareAndSwap(measuring, untested)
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

func lowestOf(list []*pair) *pair {
	var best *pair
	for _, p := range list {
		if p.works() && (best == nil || p.delay.Load() < best.delay.Load()) {
			best = p
		}
	}
	return best
}

// prefer 该用哪个：now 是正在用的，它还通，而且没有别的快 tolerance 以上，就接着用它；否则用最低的。
func prefer(list []*pair, now string) *pair {
	best := lowestOf(list)
	for _, p := range list {
		if p.name == now && p.works() && p.delay.Load()-best.delay.Load() < tolerance {
			return p
		}
	}
	return best
}

// current 连着的时候自动择优正在用的节点。没连着是空串：刚启动时直接用最低的。
func (e *core) current() string {
	if !e.isRunning() {
		return ""
	}
	return e.via()
}

// pinned 固定的节点；没固定，或者它已经不在了，是空串。
func (e *core) pinned() string {
	if name := get().Node; e.find(name) != nil {
		return name
	}
	return ""
}

// ready 有没有能用的。need 是固定的节点，只有它通了才算；空串是哪个都行。
func (e *core) ready(need string) bool {
	if p := e.find(need); need != "" && p != nil {
		return p.works()
	}
	return lowestOf(e.list()) != nil
}

// unfinished 还有没下结论的。
func (e *core) unfinished() bool {
	return slices.ContainsFunc(e.list(), func(p *pair) bool { return p.delay.Load() == measuring || p.doubt.Load() })
}

// ---------- 一轮一轮地测 ----------
// 返回这一轮算不算数：被取消，或者被新的一轮顶掉时是 false。
// quiet 是自动进行的：界面上不转圈，保留原来的数字，测完一个换一个。

const (
	gone = iota
	none
	some
)

// hunt 尽快找到能用的：先每个试一次，有能用的就回来；一个都不通再仔细测一遍，才下结论。
func (e *core) hunt(need string, quiet bool) (int, string) {
	// 以前通的先测。先把次序记下来，排的时候别处可能在改。
	round, order := slices.Clone(e.list()), map[*pair]int32{}
	for _, p := range round {
		if order[p] = p.last.Load(); order[p] == 0 {
			order[p] = 1 << 30
		}
	}
	slices.SortStableFunc(round, func(a, b *pair) int { return int(order[a] - order[b]) })
	if !e.measure(round, quickTimeout, 1, quiet, &need) {
		return gone, ""
	}
	if e.ready(need) {
		return some, ""
	}
	// 原因和第二遍一起查，不用等测完。
	reason := make(chan string, 1)
	go func() { reason <- e.diagnose() }()
	if !e.run(&need, quiet) {
		return gone, ""
	}
	if e.ready(need) {
		return some, ""
	}
	select {
	case why := <-reason:
		return none, why
	case <-e.alive().Done():
		return gone, ""
	}
}

// run 每个仔细测：5 秒，试两次。need 不为 nil 时，结果够用了就提前结束，剩下的留给 rest。
func (e *core) run(need *string, quiet bool) bool {
	if !e.measure(e.list(), testTimeout, 2, quiet, need) {
		return false
	}
	if !e.unfinished() {
		e.set(func() { e.tested = time.Now() })
	}
	return true
}

// rest 把还没测完的、只试过一次没通过的补上。有更快的会换过去。
func (e *core) rest() bool {
	left := []*pair{}
	for _, p := range e.list() {
		if d := p.delay.Load(); d == measuring || d == untested || p.doubt.Load() {
			left = append(left, p)
		}
	}
	if len(left) > 0 && !e.measure(left, testTimeout, 2, true, nil) {
		return false
	}
	e.set(func() { e.tested = time.Now() })
	return true
}

func (e *core) alive() context.Context {
	e.mu.Lock()
	defer e.mu.Unlock()
	if e.life == nil {
		return context.Background()
	}
	return e.life
}

func (e *core) measure(round []*pair, limit time.Duration, tries int, quiet bool, need *string) bool {
	mine := e.turn.Add(1)
	e.round.Lock()
	defer e.round.Unlock()
	if e.turn.Load() != mine {
		return false
	}
	e.done.Store(0)
	if !quiet {
		for _, p := range round {
			p.delay.Store(measuring)
			p.doubt.Store(false)
		}
	}
	e.set(func() { e.busy, e.quiet = !quiet, quiet })
	e.version.Add(1)

	life, stop := context.WithCancel(e.alive())
	defer stop()
	var passed atomic.Int32
	var wait sync.WaitGroup
	slots := make(chan struct{}, testThreads)
	for _, p := range round {
		wait.Add(1)
		go func() {
			defer wait.Done()
			select {
			case slots <- struct{}{}:
			case <-life.Done():
				return
			}
			defer func() { <-slots }()
			delay := e.probe(life, e.target(p.name), limit, tries)
			if delay == untested || e.turn.Load() != mine {
				return
			}
			// 只试一次没通过，不下结论：留着原来的，等 rest 再测。
			if delay > 0 || tries > 1 {
				p.set(delay)
				p.seen.Store(mine)
			}
			if delay > 0 {
				passed.Add(1)
			}
			e.done.Add(1)
			e.version.Add(1)
		}()
	}
	all := make(chan struct{})
	go func() { wait.Wait(); close(all) }()

	var wanted *pair
	if need != nil && *need != "" {
		wanted = e.find(*need)
	}
	look := time.NewTicker(50 * time.Millisecond)
	defer look.Stop()
	finished, enough := false, time.Time{}
	for !finished && life.Err() == nil && e.turn.Load() == mine {
		select {
		case <-all:
			finished = true
		case <-life.Done():
		case now := <-look.C:
			switch {
			case need == nil:
			case wanted != nil:
				finished = wanted.seen.Load() == mine // 固定了节点：它有结论就行，不用等别的
			case !enough.IsZero():
				finished = !now.Before(enough)
			case passed.Load() > 0:
				enough = now.Add(grace)
			}
		}
	}
	counts := finished && life.Err() == nil && e.turn.Load() == mine
	stop()
	<-all
	if counts {
		for _, p := range round {
			if p.seen.Load() != mine && p.delay.Load() != measuring {
				p.doubt.Store(true)
			}
		}
		e.choose()
	}
	e.set(func() { e.busy, e.quiet = false, false })
	e.version.Add(1)
	return counts
}

// choose 告诉核心用哪个（见 prefer），界面显示的和实际用的才一致。这个断了，核心会自动换到别的能用的。
func (e *core) choose() {
	e.applying.Lock()
	defer e.applying.Unlock()
	if s := selectable(groupAuto); s != nil {
		if best := prefer(e.list(), e.current()); best != nil {
			s.ForceSet(e.target(best.name))
		} else {
			s.ForceSet("")
		}
	}
}

// probe 测一条线路。中途被打断时返回 untested。
func (e *core) probe(life context.Context, name string, limit time.Duration, tries int) int32 {
	proxy := tunnel.Proxies()[name]
	if proxy == nil {
		return failed
	}
	// 偶尔丢一次包不算失败，所以仔细测时试两次。
	for attempt := 0; attempt < tries; attempt++ {
		ctx, cancel := context.WithTimeout(life, limit)
		delay, err := proxy.URLTest(ctx, testURL, nil)
		cancel()
		if life.Err() != nil {
			return untested
		}
		if err == nil && delay > 0 {
			return int32(delay)
		}
	}
	return failed
}

// diagnose 一个都不通时，看看是机场的问题还是静态 IP 的问题：绕过静态 IP 单测节点，有一个通就知道了。
// 每个只试一次，最多 10 秒。
func (e *core) diagnose() string {
	if !e.is(func() bool { return e.chained }) {
		return t("代理节点都不通。请检查网络，或更新配置", "All proxy nodes failed. Check your network or update the profile")
	}
	// 以前通过的先查。其余的隔开着查：排在一起的节点常常一起坏。
	all, order := e.list(), []*pair{}
	for _, p := range all {
		if p.last.Load() > 0 {
			order = append(order, p)
		}
	}
	for from := range askThreads {
		for i := from; i < len(all); i += askThreads {
			if all[i].last.Load() == 0 {
				order = append(order, all[i])
			}
		}
	}
	life, stop := context.WithTimeout(e.alive(), 10*time.Second)
	defer stop()
	var wait sync.WaitGroup
	var found atomic.Bool
	next := make(chan *pair)
	for range askThreads {
		wait.Add(1)
		go func() {
			defer wait.Done()
			for p := range next {
				if e.probe(life, p.name, quickTimeout, 1) > 0 {
					found.Store(true)
					stop()
				}
			}
		}()
	}
	for _, p := range order {
		select {
		case next <- p:
			continue
		case <-life.Done():
		}
		break
	}
	close(next)
	wait.Wait()
	if found.Load() {
		return t("机场节点是通的，但都连不上静态 IP。请检查静态 IP 的类型、地址、端口、用户名和密码，或是否已过期",
			"Proxy nodes work, but none can reach your static IP. Check static IP type, host, port, credentials, or expiration")
	}
	return t("机场节点都不通。请检查网络，或更新订阅", "All proxy nodes failed. Check your network or update the subscription")
}

// ---------- 没连接时看看延时 ----------

// look 的 name 是空串就全部测。
func (e *core) look(name string) {
	if e.isRunning() {
		if name == "" {
			go e.test(false)
		} else {
			go e.testOne(name)
		}
		return
	}
	e.set(e.renew)
	if _, err := e.configure(false, false); err != nil {
		e.set(func() { e.problem = err.Error() })
		return
	}
	if name != "" {
		e.one(name)
	} else if e.run(nil, false) {
		why := ""
		if lowestOf(e.list()) == nil {
			why = e.diagnose()
		}
		e.set(func() { e.problem = why })
	}
	e.calm()
	e.idle()
}

func (e *core) one(name string) {
	p := e.find(name)
	if p == nil {
		return
	}
	p.delay.Store(measuring)
	e.version.Add(1)
	p.set(e.probe(e.alive(), e.target(name), testTimeout, 2))
	e.version.Add(1)
	e.choose()
}

// ---------- 连着的时候 ----------

// test 全部重测。失败也不断开，核心会挡住流量直到恢复。
func (e *core) test(quiet bool) {
	if !e.run(nil, quiet) {
		return
	}
	why := ""
	if !e.ready(e.pinned()) {
		why = e.diagnose()
	}
	e.judge(why)
}

func (e *core) testOne(name string) {
	e.one(name)
	if need := e.pinned(); need == name || need == "" && (e.is(func() bool { return e.broken }) || !e.ready("")) {
		e.judge("")
	}
}

// fill 连上以后，把第一轮没测完和没通过的在后台补测，有更快的就换过去。
func (e *core) fill() {
	if e.unfinished() {
		go func() {
			if e.rest() {
				e.judge("")
			}
		}()
	}
}

// seek 尽快找到能用的线路，找到就换过去。
func (e *core) seek() {
	e.hunting.Add(1)
	go func() {
		defer e.hunting.Add(-1)
		e.recover()
	}()
}

func (e *core) recover() int {
	found, why := e.hunt(e.pinned(), true)
	if found == gone {
		return gone
	}
	e.judge(why)
	// 剩下的补测完。固定的节点断了时也要测，用户才知道能换成哪个。
	if (found == some || e.pinned() != "") && e.rest() {
		e.judge("")
	}
	return found
}

// dialFailed 核心的日志里又有一次从出口连不出去。
func (e *core) dialFailed() {
	if e.alarm.failed(time.Now()) && e.is(func() bool { return e.running && !e.broken }) {
		go e.suspect()
	}
}

// suspect 只测现在用的这条，不通才去找别的。单个网站的问题查到这里就停，不会显示中断。
func (e *core) suspect() {
	if !e.checking.CompareAndSwap(false, true) {
		return
	}
	defer e.checking.Store(false)
	if !e.is(func() bool { return e.running && !e.broken }) {
		return
	}
	name := e.pinned()
	if name == "" {
		name = e.via()
	}
	if p := e.find(name); p != nil {
		delay := e.probe(e.alive(), e.target(name), lineTimeout, 1)
		if delay == untested || !e.isRunning() {
			return
		}
		if delay > 0 {
			p.set(delay)
			e.version.Add(1)
			e.alarm.fine()
			e.judge("")
			return
		}
		// 只有一次不通，先不下结论：recover 会连它一起再测。
		p.doubt.Store(true)
		e.version.Add(1)
	}
	// 找了几秒还没有能用的，先显示中断，不等全部测完。
	life := e.alive()
	silent := time.AfterFunc(silentAfter, func() {
		if life.Err() == nil && !e.ready(e.pinned()) {
			e.mark("")
		}
	})
	defer silent.Stop()
	e.hunting.Add(1)
	defer e.hunting.Add(-1)
	e.recover()
}

// judge 按测完的结果更新状态。why 是一个都不通时的原因。
func (e *core) judge(why string) {
	if !e.ready(e.pinned()) {
		e.mark(why)
		return
	}
	e.set(func() {
		if !e.running {
			return
		}
		if e.broken && e.ipFailed {
			e.ip, e.ipFailed = "", false
		}
		e.broken, e.problem = false, ""
	})
}

func (e *core) mark(why string) {
	text := t("链路断了，正在挡住流量等它恢复。", "Connection dropped. Blocking traffic until it recovers. ") + why
	if name := e.pinned(); name != "" {
		text = t("你固定的节点「"+name+"」断了，正在挡住流量。可以换一个，或改回自动择优",
			"Pinned node \""+name+"\" dropped. Blocking traffic. Pick another or switch back to Auto")
	}
	e.set(func() {
		if e.running {
			e.broken, e.problem, e.again = true, text, time.Now().Add(retryEvery)
		}
	})
}

// pick 换节点：马上生效，不排在测速后面。已有的连接断开重连。
// 正在启动的话，连上后会按最新的选择再设一次。
func (e *core) pick() {
	if !e.isRunning() {
		return
	}
	e.selectExit()
	closeAll()
	e.set(func() { e.ip, e.geo, e.ipFailed = "", "", false })
	switch {
	case e.ready(e.pinned()):
		e.judge("")
	case e.is(func() bool { return e.broken }):
		e.seek()
	default:
		e.suspect() // 选的这个还没测过，或者上次不通：马上看一下
	}
}

func (e *core) selectExit() {
	e.applying.Lock()
	defer e.applying.Unlock()
	name, to := get().Node, groupAuto
	if name != "" && e.find(name) != nil {
		to = e.target(name)
	}
	force(groupExit, to)
	e.set(func() { e.picked = name })
}

// changed 用户换了静态 IP、节点或配置。
func (e *core) changed() {
	e.changes.Add(1)
	if e.is(func() bool { return e.starting }) {
		e.hurry() // 正在启动：那边会按新的重新来
		return
	}
	e.post(func() { e.reload(true) })
}

// reload 静态 IP、节点或虚拟网卡变了：运行中先换配置，再重新测。
// 新的不能用就接着用原来的，只提示，不断开。
func (e *core) reload(measure bool) {
	if e.isRunning() {
		if measure {
			e.forget()
		}
		applied, err := e.configure(true, get().Tun)
		if !applied {
			say(t("新的设置用不了，还在用原来的：", "New settings were rejected; still using the previous ones: ") + err.Error())
		} else {
			closeAll()
			text := ""
			if err != nil {
				// 虚拟网卡或系统代理没弄好：先让认系统代理的程序走 Flow，过一阵再试。
				text = err.Error()
				_ = setProxy(e.currentPort(), true)
			}
			e.set(func() {
				e.exposed, e.reopen = text, time.Now().Add(20*time.Second)
				if text != "" {
					e.tunOn = false
				}
				e.ip, e.geo, e.ipFailed = "", "", false
			})
		}
		if measure {
			go e.test(false)
		} else {
			e.fill()
		}
		return
	}
	if measure {
		e.forget()
		e.look("")
	}
}

// ---------- 从日志里认出断线 ----------

// alarm 10 秒内有 3 次从出口连不出去才算。单个网站打不开也会凑够次数，
// 所以报过一次要隔一阵子才再报；查了没问题，下次隔得更久。
type alarm struct {
	mu    sync.Mutex
	times [2]time.Time
	next  time.Time
	gap   time.Duration
}

const alarmGap = 15 * time.Second

func (a *alarm) reset() {
	a.mu.Lock()
	defer a.mu.Unlock()
	a.times, a.next, a.gap = [2]time.Time{}, time.Time{}, alarmGap
}

func (a *alarm) failed(now time.Time) bool {
	a.mu.Lock()
	defer a.mu.Unlock()
	third := !a.times[0].IsZero() && now.Sub(a.times[0]) <= 10*time.Second
	a.times[0], a.times[1] = a.times[1], now
	if !third || now.Before(a.next) {
		return false
	}
	// 很久没报过，重新从最短的间隔算。
	if a.gap == 0 || now.Sub(a.next) > 2*time.Minute {
		a.gap = alarmGap
	}
	a.next, a.times = now.Add(a.gap), [2]time.Time{}
	return true
}

func (a *alarm) fine() {
	a.mu.Lock()
	defer a.mu.Unlock()
	a.gap = min(time.Minute, a.gap*2)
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
