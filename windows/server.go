package main

import (
	"crypto/rand"
	_ "embed"
	"encoding/hex"
	"encoding/json"
	"errors"
	"io"
	"mime"
	"net"
	"net/http"
	"path"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/NIXNAUG/Flow/assets"
	"github.com/metacubex/mihomo/tunnel/statistic"
)

// 界面和安卓版是同一个网页。网页里的 app.xxx() 由 bridge.js 转成对这里的请求。
// 只在本机监听，地址里带随机口令，别的程序和网页都猜不到。

//go:embed bridge.js
var bridge []byte

//go:embed icon.png
var iconPNG []byte

var (
	sayMu  sync.Mutex
	saying []string
)

// say 在界面上弹一条提示，下次刷新状态时带过去。
func say(text string) {
	sayMu.Lock()
	defer sayMu.Unlock()
	if len(saying) < 5 {
		saying = append(saying, text)
	}
}

func said() []string {
	sayMu.Lock()
	defer sayMu.Unlock()
	all := saying
	saying = nil
	return all
}

func serve() (string, error) {
	l, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		return "", err
	}
	secret := make([]byte, 16)
	if _, err = rand.Read(secret); err != nil {
		return "", err
	}
	root := "/" + hex.EncodeToString(secret) + "/"
	host := l.Addr().String()
	handler := http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		// 核对 Host，防止别的网站把域名指到 127.0.0.1 来冒充。
		if r.Host != host || !strings.HasPrefix(r.URL.Path, root) {
			http.NotFound(w, r)
			return
		}
		name := strings.TrimPrefix(r.URL.Path, root)
		w.Header().Set("Cache-Control", "no-store")
		w.Header().Set("X-Content-Type-Options", "nosniff")
		if call, ok := strings.CutPrefix(name, "api/"); ok {
			// 跨站的网页发不出带自定义头的请求。
			if r.Method != "POST" || r.Header.Get("X-Flow") != "1" {
				http.Error(w, "forbidden", http.StatusForbidden)
				return
			}
			body, _ := io.ReadAll(io.LimitReader(r.Body, maxBody*2))
			var args []json.RawMessage
			_ = json.Unmarshal(body, &args)
			w.Header().Set("Content-Type", "text/plain; charset=utf-8")
			_, _ = io.WriteString(w, reply(call, args))
			return
		}
		var data []byte
		switch name {
		case "bridge.js":
			data = bridge
		case "icon.png":
			data = iconPNG
		default:
			var missing error
			if data, missing = assets.Files.ReadFile(name); missing != nil {
				http.NotFound(w, r)
				return
			}
		}
		if name == "index.html" {
			root := `<html lang="zh-CN">`
			if dark() {
				root = `<html lang="zh-CN" class="dark">` // 不等脚本运行，第一眼就是深色
			}
			data = []byte(strings.NewReplacer(`<html lang="zh-CN">`, root, `<title>`, `<link rel="icon" href="icon.png"><title>`,
				`<script src="jsqr.js">`, `<script src="bridge.js"></script><script src="jsqr.js">`).Replace(string(data)))
		}
		w.Header().Set("Content-Type", kindOf(name))
		_, _ = w.Write(data)
	})
	go func() { _ = http.Serve(l, handler) }()
	return "http://" + host + root + "index.html", nil
}

func kindOf(name string) string {
	switch path.Ext(name) {
	case ".html":
		return "text/html; charset=utf-8"
	case ".js":
		return "text/javascript; charset=utf-8"
	}
	return mime.TypeByExtension(path.Ext(name))
}

func text(args []json.RawMessage, i int) string {
	var s string
	if i < len(args) {
		_ = json.Unmarshal(args[i], &s)
	}
	return s
}

func yes(args []json.RawMessage) bool {
	var b bool
	if len(args) > 0 {
		_ = json.Unmarshal(args[0], &b)
	}
	return b
}

// platform 告诉网页是哪种电脑，有几句文字不一样。
func platform() string {
	if systemName == "darwin" {
		return "mac"
	}
	return "windows"
}

// reply 网页的调用交给谁。Mac 的窗口进程会换成转给后台进程。
var reply = answer

// answer 一个方法对应安卓版 MainActivity.Bridge 里的同名方法。
func answer(call string, args []json.RawMessage) string {
	switch call {
	case "state":
		return toJSON(state())
	case "pairs":
		list := []node{}
		for _, p := range engine.list() {
			list = append(list, node{"n": p.name, "t": p.kind, "d": p.delay.Load()})
		}
		return toJSON(list)
	case "profiles":
		return toJSON(profileList())
	case "form":
		lang := "en"
		if chinese() {
			lang = "zh"
		}
		s := get()
		return toJSON(node{"os": platform(), "style": s.Style, "theme": s.Theme, "lang": lang, "exit": exitForm()})
	case "paste":
		return readClipboard()
	case "toggle":
		engine.toggle()
	case "pick":
		name := text(args, 0)
		if p := engine.find(name); p != nil && p.delay.Load() == failed {
			say(t("这个组合不通，不能用", "This route is unreachable"))
			break
		}
		edit(func(s *settings) { s.Node = name })
		go engine.pick()
	case "testOne":
		if name := text(args, 0); engine.find(name) != nil && !engine.is(func() bool { return engine.busy }) {
			engine.whenever(func() { engine.testOne(name) }, func() { engine.look(name) })
		}
	case "test":
		if !engine.is(func() bool { return engine.busy || engine.starting }) {
			engine.whenever(func() { engine.test(false) }, func() { engine.look("") })
		}
	case "style":
		style := text(args, 0)
		edit(func(s *settings) { s.Style = style })
	case "checkIp":
		engine.lookUp(false)
	case "ipAuto":
		edit(func(s *settings) { s.IPAuto = yes(args) })
	case "stay":
		edit(func(s *settings) { s.Stay = yes(args) })
	case "saveExit":
		saveExit(text(args, 0))
	case "saveExitLink":
		link := text(args, 0)
		background(func() error {
			exit, err := oneNode(link)
			if err != nil {
				return err
			}
			delete(exit, "name")
			delete(exit, "dialer-proxy")
			exitChanged(exit)
			return nil
		})
	case "clearExit":
		exitChanged(nil)
	case "addNode":
		body := text(args, 0)
		background(func() error { return addNode(body) })
	case "removeNode":
		name := text(args, 0)
		if len(engine.list()) <= 1 && engine.isActive() {
			say(t("正在用这个节点，先停止再删除", "This node is in use. Stop first before deleting"))
			break
		}
		background(func() error { return removeNode(name) })
	case "addProfile":
		source, name := strings.TrimSpace(text(args, 0)), strings.TrimSpace(text(args, 1))
		say(t("正在添加…", "Adding…"))
		background(func() error {
			p := profile{ID: strconv.FormatInt(time.Now().UnixMilli(), 36), Name: name}
			if isLink(source) {
				p.URL = source
			}
			if err := fill(p, source); err != nil {
				return err
			}
			edit(func(s *settings) { s.Profile = p.ID })
			say(t("已添加，正在测延时", "Added. Testing latency…"))
			switched()
			return nil
		})
	case "syncProfile":
		id := text(args, 0)
		background(func() error { return syncProfiles(id) })
	case "useProfile":
		id := text(args, 0)
		if p := currentProfile(); p != nil && p.ID == id || findProfile(id) == nil {
			break
		}
		edit(func(s *settings) { s.Profile = id })
		background(func() error { switched(); return nil })
	case "editProfile":
		editProfile(text(args, 0), strings.TrimSpace(text(args, 1)), strings.TrimSpace(text(args, 2)))
	case "deleteProfile":
		id := text(args, 0)
		p := currentProfile()
		using := p != nil && p.ID == id
		if using && engine.isActive() {
			say(t("正在用这份配置。先停止，或者换到另一份，再删除", "Profile is in use. Stop or switch to another profile before deleting"))
			break
		}
		removeProfile(id)
		say(t("已删除", "Deleted"))
		if using {
			background(func() error { switched(); return nil })
		}
	case "copyLink":
		if p := findProfile(text(args, 0)); p != nil && writeClipboard(p.URL) {
			say(t("已复制链接", "Link copied"))
		}
	case "theme":
		theme := text(args, 0)
		edit(func(s *settings) { s.Theme = theme })
	case "night":
		paintTitle(yes(args))
	case "lang":
		lang := text(args, 0)
		edit(func(s *settings) { s.Lang = lang })
	case "tun":
		on := yes(args)
		if engine.is(func() bool { return engine.starting }) {
			say(t("正在启动，稍后再改", "Starting up. Try again in a moment"))
			break
		}
		edit(func(s *settings) { s.Tun = on })
		if engine.isRunning() {
			engine.post(func() { engine.reload(false) })
		}
	case "licenses":
		data, _ := assets.Files.ReadFile("THIRD_PARTY.txt")
		return string(data)
	case "checkUpdate":
		say(t("正在查新版本…", "Checking for updates…"))
		background(func() error {
			edit(func(s *settings) { s.UpdateLater = "" })
			found, err := checkUpdate()
			if err == nil && !found {
				say(t("已经是最新版本", "Already up to date"))
			}
			return err
		})
	case "update":
		background(installUpdate)
	case "laterUpdate":
		version := text(args, 0)
		edit(func(s *settings) { s.UpdateLater = version })
	case "autoUpdate":
		edit(func(s *settings) { s.AutoUpdate = yes(args) })
	}
	return ""
}

func toJSON(v any) string {
	b, _ := json.Marshal(v)
	return string(b)
}

func background(task func() error) {
	go func() {
		if err := task(); err != nil {
			say(err.Error())
		}
	}()
}

func state() node {
	e, s := engine, get()
	exit, exitErr := exitNode()
	good, seen := 0, false
	pairs := e.list()
	for _, p := range pairs {
		d := p.delay.Load()
		if d > 0 {
			good++
		}
		if d != untested {
			seen = true
		}
	}
	e.mu.Lock()
	running, starting, broken, busy, problem := e.running, e.starting, e.broken, e.busy, e.problem
	quiet, exposed := e.quiet, e.running && e.exposed != ""
	if problem == "" && e.running {
		problem = e.exposed
	}
	ip, geo, ipBusy, ipAt, since, tunOn, port := e.ip, e.geo, e.ipBusy, e.ipAt, e.since, e.tunOn, e.port
	e.mu.Unlock()
	if exitErr != nil && problem == "" {
		problem = exitErr.Error()
	}
	phase, now, secs := "stopped", "", 0
	var up, down, upAll, downAll int64
	switch {
	case running:
		phase = "running"
		if now = s.Node; now == "" {
			now = e.via()
		}
		secs = int(time.Since(since).Seconds())
		up, down = statistic.DefaultManager.Now()
		upAll, downAll = statistic.DefaultManager.Total()
		if !broken && !ipBusy {
			if ip == "" {
				e.lookUp(false)
			} else if s.IPAuto && time.Since(ipAt) > ipEvery {
				e.lookUp(true)
			}
		}
	case starting:
		phase = "pairing"
	}
	delay := int32(0)
	if p := e.find(now); p != nil {
		delay = p.delay.Load()
	}
	lang := "en"
	if chinese() {
		lang = "zh"
	}
	out := node{
		"phase": phase, "problem": problem, "exposed": exposed, "broken": broken, "busy": busy, "quiet": quiet, "done": e.done.Load(),
		"nodes": len(pairs), "good": good, "tested": seen, "version": e.version.Load(), "via": now, "fixed": s.Node, "delay": delay,
		"ip": ip, "ipBusy": ipBusy, "geo": geo, "ipAuto": s.IPAuto, "stay": s.Stay,
		"secs": secs, "up": up, "down": down, "upTotal": upAll, "downTotal": downAll,
		"chained": exit != nil || exitErr != nil, "server": exitLabel(exit), "exitType": exitKind(exit),
		"phoneOn": tunOn, "tun": s.Tun, "port": port, "theme": s.Theme, "langSet": s.Lang, "lang": lang,
		"ver": version, "newLater": s.UpdateLater, "autoUpdate": s.AutoUpdate, "say": said(),
	}
	update.put(out)
	if p := currentProfile(); p != nil {
		out["profile"], out["profileId"], out["used"], out["total"] = p.Name, p.ID, p.Used, p.Total
	}
	return out
}

// ---------- 静态 IP ----------

func truth(n node, key string) bool { b, _ := n[key].(bool); return b }

func number(v any) int {
	switch x := v.(type) {
	case int:
		return x
	case float64:
		return int(x)
	}
	return 0
}

func exitKind(n node) string {
	kind := str(n, "type")
	if truth(n, "tls") {
		switch kind {
		case "http":
			return "https"
		case "socks5":
			return "socks5s"
		}
	}
	return kind
}

func exitLabel(n node) string {
	if n == nil {
		return ""
	}
	host := str(n, "server")
	if port := number(n["port"]); port > 0 {
		host = net.JoinHostPort(host, strconv.Itoa(port))
	}
	return host
}

func exitForm() node {
	n, err := exitNode()
	if err != nil || n == nil {
		return node{"type": ""}
	}
	return node{"type": str(n, "type"), "tls": truth(n, "tls"), "skip": truth(n, "skip-cert-verify"), "server": str(n, "server"),
		"port": strconv.Itoa(number(n["port"])), "user": str(n, "username"), "hasPass": str(n, "password") != ""}
}

// saveExit 常见的几种直接填。密码留空表示沿用原来的。
func saveExit(body string) {
	var form struct {
		Type, Server, User, Pass string
		TLS, Skip                bool
		Port                     int
	}
	if json.Unmarshal([]byte(body), &form) != nil {
		return
	}
	if before, _ := exitNode(); form.Pass == "" && before != nil {
		form.Pass = str(before, "password")
	}
	exit := node{"type": form.Type, "server": strings.TrimSpace(form.Server), "port": form.Port}
	if user := strings.TrimSpace(form.User); user != "" {
		exit["username"], exit["password"] = user, form.Pass
	}
	if form.TLS {
		exit["tls"], exit["skip-cert-verify"] = true, form.Skip
	}
	exitChanged(exit)
}

func exitChanged(exit node) {
	setExit(exit)
	if len(engine.list()) == 0 {
		if exit == nil {
			say(t("已清空，之后直接走代理", "Cleared. Traffic will exit directly via proxy nodes"))
		} else {
			say(t("已保存，再添加一份代理配置就能用了", "Saved. Add a proxy profile to get started"))
		}
		return
	}
	if exit == nil {
		say(t("已清空，现在直接走代理，正在测延时", "Cleared. Testing proxy node latency…"))
	} else {
		say(t("已保存，正在测延时", "Saved. Testing latency…"))
	}
	engine.changed()
}

// ---------- 配置列表 ----------

var (
	updatingMu sync.Mutex
	updating   = map[string]bool{}
)

func profileList() []node {
	list := []node{}
	using := currentProfile()
	updatingMu.Lock()
	defer updatingMu.Unlock()
	for _, p := range get().Profiles {
		list = append(list, node{"id": p.ID, "name": p.Name, "url": p.URL, "at": p.At, "count": p.Count, "used": p.Used, "total": p.Total,
			"on": using != nil && using.ID == p.ID, "busy": updating[p.ID]})
	}
	return list
}

// fill 取来节点，存进这份配置。
func fill(p profile, source string) error {
	mark := func(on bool) { updatingMu.Lock(); updating[p.ID] = on; updatingMu.Unlock() }
	mark(true)
	defer mark(false)
	got, err := fetchNodes(source)
	if err != nil {
		return err
	}
	if p.Name == "" {
		if p.Name = got.name; p.Name == "" {
			p.Name = titleOf(source)
		}
	}
	p.At, p.Count, p.Used, p.Total, p.Expire = time.Now().UnixMilli(), len(got.nodes), got.used, got.total, got.until
	return saveProfile(p, got.nodes)
}

// syncProfiles 空串表示全部更新。
func syncProfiles(id string) error {
	using := ""
	if p := currentProfile(); p != nil {
		using = p.ID
	}
	count, mine, problems := 0, false, []string{}
	for _, p := range get().Profiles {
		if p.URL == "" || id != "" && id != p.ID {
			continue
		}
		if err := fill(p, p.URL); err != nil {
			problems = append(problems, p.Name+t("：", ": ")+err.Error())
			continue
		}
		count++
		mine = mine || p.ID == using
	}
	if mine {
		switched()
	}
	switch {
	case len(problems) > 0:
		return errors.New(strings.Join(problems, "\n"))
	case count == 0:
		say(t("本地配置不用更新", "Local profiles do not need updating"))
	default:
		say(t("已更新", "Updated"))
	}
	return nil
}

func editProfile(id, name, link string) {
	p := findProfile(id)
	if p == nil {
		return
	}
	moved := isLink(link) && link != p.URL
	if name != "" {
		p.Name = name
	}
	if moved {
		p.URL = link
	}
	_ = saveProfile(*p, nil)
	if moved {
		background(func() error { return syncProfiles(id) })
	} else {
		say(t("已保存", "Saved"))
	}
}

const manual = "manual"

// addNode 手动填的节点都放在同一份本地配置里。重名的替换掉。
func addNode(body string) error {
	n, err := oneNode(body)
	if err != nil {
		return err
	}
	p := findProfile(manual)
	if p == nil {
		p = &profile{ID: manual, Name: t("手动添加", "Manual")}
	}
	nodes := []node{}
	for _, old := range loadNodes(manual) {
		if str(old, "name") != str(n, "name") {
			nodes = append(nodes, old)
		}
	}
	before := len(nodes)
	if nodes = cleanNodes(append(nodes, n)); len(nodes) <= before {
		return errors.New(t("换个名称：不能空着，也不要带「流量、到期、官网」这类字", "Use another name: cannot be empty or contain keywords like Traffic, Expire, or Website"))
	}
	p.At, p.Count = time.Now().UnixMilli(), len(nodes)
	if err := saveProfile(*p, nodes); err != nil {
		return err
	}
	edit(func(s *settings) { s.Profile = manual })
	say(t("已加到「手动添加」，正在测延时", "Added to Manual profile. Testing latency…"))
	switched()
	return nil
}

func removeNode(name string) error {
	p := findProfile(manual)
	if p == nil {
		return nil
	}
	nodes := []node{}
	for _, n := range loadNodes(manual) {
		if str(n, "name") != name {
			nodes = append(nodes, n)
		}
	}
	p.Count = len(nodes)
	if err := saveProfile(*p, nodes); err != nil {
		return err
	}
	say(t("已删除", "Deleted"))
	switched()
	return nil
}

// switched 换了配置，或者正在用的那份更新了：换上它的节点，再重新测延时。
func switched() {
	nodes := currentNodes()
	kept := false
	for _, n := range nodes {
		kept = kept || str(n, "name") == get().Node
	}
	if !kept {
		edit(func(s *settings) { s.Node = "" })
	}
	if !engine.isActive() {
		engine.use(engine.match(nodes))
	}
	if len(nodes) > 0 {
		engine.changed()
	}
}
