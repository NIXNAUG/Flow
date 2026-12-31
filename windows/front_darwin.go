package main

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"io"
	"net"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"strconv"
	"sync"
	"time"
)

// 窗口进程：普通用户运行。给窗口提供网页，把调用转给后台进程，自己只做和桌面有关的事。
// 它意外退出时后台进程照常运行，流量仍受保护，再打开就接上。

var daemon = &http.Client{
	Timeout: 30 * time.Second,
	Transport: &http.Transport{
		DialContext: func(ctx context.Context, _, _ string) (net.Conn, error) {
			return (&net.Dialer{Timeout: 2 * time.Second}).DialContext(ctx, "unix", coreSocket)
		},
		IdleConnTimeout: 20 * time.Second,
	},
}

// askCore 问后台进程。它正在重启时连不上，等一小会儿；已经发出去的不重发，免得点一次做两次。
func askCore(call string, wait time.Duration, args ...any) (string, error) {
	body, _ := json.Marshal(args)
	if args == nil {
		body = []byte("[]")
	}
	for end := time.Now().Add(wait); ; time.Sleep(150 * time.Millisecond) {
		response, err := daemon.Post("http://flow/api/"+call, "application/json", bytes.NewReader(body))
		if err != nil {
			var op *net.OpError
			if errors.As(err, &op) && op.Op == "dial" && time.Now().Before(end) {
				continue
			}
			return "", err
		}
		data, err := io.ReadAll(response.Body)
		_ = response.Body.Close()
		if err == nil && response.StatusCode != 200 {
			err = errors.New("core " + strconv.Itoa(response.StatusCode))
		}
		return string(data), err
	}
}

// frontAnswer 网页的调用先到这里。
func frontAnswer(call string, args []json.RawMessage) string {
	switch call {
	case "paste":
		return readClipboard()
	case "night":
		paintTitle(yes(args))
		return ""
	case "copyLink":
		if link, err := askCore("link", time.Second, text(args, 0)); err == nil && link != "" && writeClipboard(link) {
			say(t("已复制链接", "Link copied"))
		}
		return ""
	case "removeCore":
		go uninstall()
		return ""
	}
	raw := make([]any, len(args))
	for i := range args {
		raw[i] = args[i]
	}
	out, err := askCore(call, 3*time.Second, raw...)
	if err != nil {
		return ""
	}
	switch call {
	case "theme":
		remember(func(s *settings) { s.Theme = text(args, 0) })
	case "lang":
		remember(func(s *settings) { s.Lang = text(args, 0) })
		refresh()
	case "stay", "toggle", "pick":
		refresh()
	case "state":
		// 窗口进程自己的提示也放进去。
		if mine := said(); len(mine) > 0 {
			var s map[string]any
			d := json.NewDecoder(bytes.NewReader([]byte(out)))
			d.UseNumber()
			if d.Decode(&s) == nil {
				old, _ := s["say"].([]any)
				for _, line := range mine {
					old = append(old, line)
				}
				s["say"] = old
				out = toJSON(s)
			}
		}
	}
	return out
}

// remember 只记在内存里。设置文件归后台进程管。
func remember(change func(*settings)) {
	prefsMu.Lock()
	change(&prefs)
	prefsMu.Unlock()
}

// ---------- 状态 ----------

var (
	nowMu sync.Mutex
	now   coreStatus
	poke  = make(chan struct{}, 1)
)

func current() coreStatus { nowMu.Lock(); defer nowMu.Unlock(); return now }

func refresh() {
	select {
	case poke <- struct{}{}:
	default:
	}
}

// watchCore 更新菜单栏。窗口收起来时，链路断了、恢复了、没连上各通知一次。
func watchCore() {
	first, taking := true, ""
	for tick := time.NewTicker(2 * time.Second); ; {
		raw, err := askCore("status", 0)
		var s coreStatus
		if err == nil {
			err = json.Unmarshal([]byte(raw), &s)
		}
		if err != nil {
			s = current()
			s.Phase, s.Broken, s.Problem = "lost", false, ""
		}
		nowMu.Lock()
		old := now
		now = s
		nowMu.Unlock()
		if first || s != old {
			showStatus(s)
		}
		if !first && !windowVisible() && err == nil && old.Phase != "lost" {
			switch {
			case s.Broken && !old.Broken:
				notify(t("链路断了", "Connection dropped"), t("正在挡住流量，恢复后会自动接上", "Traffic is blocked until the connection recovers"))
			case !s.Broken && old.Broken && s.Phase == "running":
				notify(t("链路恢复了", "Connection restored"), t("流量照常走代理", "Traffic is going through the proxy again"))
			case s.Problem != "" && s.Problem != old.Problem:
				notify(t("没有连上", "Could not connect"), s.Problem)
			}
		}
		first = false
		if s.Installer != "" && s.Installer != taking {
			taking = s.Installer
			go openInstaller(s.Installer)
		}
		select {
		case <-tick.C:
		case <-poke:
			time.Sleep(100 * time.Millisecond)
		}
	}
}

func statusLine(s coreStatus) string {
	switch {
	case s.Phase == "lost":
		return t("后台程序没有响应", "Background service is not responding")
	case s.Broken:
		return t("链路中断，正在挡住流量", "Disconnected, blocking traffic")
	case s.Phase == "running":
		line := s.Via
		if line == "" {
			line = t("运行中", "Running")
		}
		if s.Delay > 0 {
			line += "  " + strconv.Itoa(s.Delay) + " ms"
		}
		return line
	case s.Phase == "pairing":
		return t("正在配对", "Testing routes")
	}
	return t("已停止", "Stopped")
}

// ---------- 打开、退出 ----------

// connect 连上后台进程。没装，或者和自己不是同一份，就装一次。
func connect() bool {
	for {
		wait := time.Duration(0)
		if coreInstalled() {
			wait = 6 * time.Second
		}
		if hello(wait) {
			return true
		}
		if os.Getenv("FLOW_SOCKET") != "" {
			return false
		}
		err := installCore()
		if err == nil {
			if hello(12 * time.Second) {
				return true
			}
			err = errors.New(t("后台程序装好了，但没有启动", "The background service was installed but did not start"))
		}
		text := err.Error()
		if errors.Is(err, errDenied) {
			text = t("没有后台程序，Flow 不能建立虚拟网卡，也不能连接。", "Without the background service Flow cannot connect.")
		}
		if !confirm(t("后台程序没有装上", "Background service not installed"), text, t("再试一次", "Try again"), t("退出", "Quit")) {
			return false
		}
	}
}

func hello(wait time.Duration) bool {
	raw, err := askCore("hello", wait, systemChinese())
	var h coreHello
	return err == nil && json.Unmarshal([]byte(raw), &h) == nil && h.Hash == selfHash()
}

// start 窗口程序起来以后在后台做的事。
func start() {
	if !connect() {
		endApp()
		return
	}
	var form struct{ Theme string }
	if raw, err := askCore("form", time.Second); err == nil {
		_ = json.Unmarshal([]byte(raw), &form)
	}
	var s struct{ LangSet string }
	if raw, err := askCore("state", time.Second); err == nil {
		_ = json.Unmarshal([]byte(raw), &s)
	}
	remember(func(p *settings) { p.Theme, p.Lang = form.Theme, s.LangSet })
	reply = frontAnswer
	at, err := serve()
	if err != nil {
		confirm(t("Flow 打不开", "Flow could not start"), err.Error(), t("退出", "Quit"), "")
		endApp()
		return
	}
	openWindow(at)
	go watchCore()
}

// leave 用户点退出：先让后台进程停止代理、还原设置。
func leave() {
	_, _ = askCore("close", 0)
}

func uninstall() {
	if _, err := askCore("close", 0); err != nil {
		logLine("close " + err.Error())
	}
	switch err := removeCore(); {
	case errors.Is(err, errDenied):
		say(t("没有卸载。代理已经停止", "Not removed. The proxy has been stopped"))
	case err != nil:
		say(t("没有卸载干净：", "Could not remove it: ") + err.Error())
	default:
		confirm(t("后台程序已卸载", "Background service removed"),
			t("现在可以把 Flow 拖进废纸篓。订阅和静态 IP 还留着，重新安装后能接着用。", "You can now move Flow to the Trash. Your profiles and static IP are kept in case you reinstall."), t("退出", "Quit"), "")
		endApp()
	}
}

// openInstaller 把后台进程下载好的安装包取到自己的目录，再核对一次才打开。
func openInstaller(sum string) {
	err := func() error {
		base, err := os.UserCacheDir()
		if err != nil {
			return err
		}
		dir := filepath.Join(base, "io.github.nixnaug.flow")
		if err = os.MkdirAll(dir, 0o700); err != nil {
			return err
		}
		response, err := daemon.Post("http://flow/api/installer", "", nil)
		if err != nil {
			return err
		}
		defer response.Body.Close()
		path := filepath.Join(dir, installerName)
		_ = os.Remove(path)
		file, err := os.OpenFile(path, os.O_CREATE|os.O_EXCL|os.O_WRONLY, 0o600)
		if err != nil {
			return err
		}
		_, err = io.Copy(file, response.Body)
		if err = errors.Join(err, file.Close()); err != nil {
			return err
		}
		if got, err := hashFile(path); err != nil || got != sum {
			_ = os.Remove(path)
			return errors.New(t("安装包没下载完整，请再试一次", "Incomplete download. Please try again"))
		}
		return exec.Command("/usr/bin/open", path).Run()
	}()
	_, _ = askCore("installerDone", time.Second)
	if err != nil {
		say(err.Error())
		return
	}
	say(t("下载好了。先退出 Flow，再把新的 Flow 拖进「应用程序」替换", "Downloaded. Quit Flow, then drag the new Flow into Applications"))
}
