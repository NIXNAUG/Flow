package main

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"os"
	"os/signal"
	"path/filepath"
	"runtime"
	"strings"
	"sync"
	"sync/atomic"
	"syscall"
	"time"

	"golang.org/x/sys/unix"
)

// 后台进程：同一个程序加 --core，由 launchd 以 root 启动。
// 代理核心、设置、虚拟网卡都在这里。只听一个 Unix socket，窗口进程从那里转来网页的调用。

const coreLabel = "io.github.nixnaug.flow.core"

// coreSocket 只有 root 能在 /var/run 里建文件，所以窗口进程连上的一定是真的后台进程。
var coreSocket = "/var/run/io.github.nixnaug.flow.sock"

var (
	coreMode  bool
	userZh    atomic.Bool  // 窗口进程告诉的系统语言，root 自己查不到
	installer atomic.Value // 下载并核对好的安装包的校验值
	lastCheck atomic.Int64
)

func runCore() int {
	coreMode = true
	_ = os.Setenv("SKIP_SYSTEM_IPV6_CHECK", "1")
	root := os.Geteuid() == 0
	dir := dataDir(root)
	if root {
		if err := errors.Join(joinGroup(), ownDir(dir)); err != nil {
			fmt.Fprintln(os.Stderr, err)
			return 1
		}
	} else {
		dir = testHooks(dir)
	}
	if err := os.MkdirAll(dir, 0o700); err != nil {
		fmt.Fprintln(os.Stderr, err)
		return 1
	}
	// 只能有一个，不然两个会抢同一份设置和网卡。
	lock, err := os.OpenFile(filepath.Join(dir, "lock"), os.O_CREATE|os.O_RDWR|syscall.O_NOFOLLOW, 0o600)
	if err == nil {
		err = unix.Flock(int(lock.Fd()), unix.LOCK_EX|unix.LOCK_NB)
	}
	if err != nil {
		fmt.Fprintln(os.Stderr, "core is already running:", err)
		return 1
	}
	defer runtime.KeepAlive(lock) // 不然会被自动回收，锁就没了
	home = dir
	lang, _ := os.ReadFile(langFile())
	userZh.Store(string(lang) == "zh")
	resume := wasRunning()
	if err := ready(dir); err != nil {
		fmt.Fprintln(os.Stderr, err)
		return 1
	}
	if !root {
		edit(func(s *settings) { s.Tun = false })
	}
	if !resume {
		dropShield() // 上次没收拾完的。要接着连的话就让它继续挡着
	}
	listener, err := listenCore()
	if err != nil {
		fmt.Fprintln(os.Stderr, err)
		return 1
	}
	if resume {
		engine.resume()
	}
	go watchKept()
	server := &http.Server{Handler: http.HandlerFunc(serveCore), ConnContext: func(ctx context.Context, c net.Conn) context.Context {
		return context.WithValue(ctx, peerKey{}, peerOf(c))
	}}
	go func() { _ = server.Serve(listener) }()

	// 关机、更新、卸载时 launchd 会发 SIGTERM：还原 DNS 和系统代理再走。
	stop := make(chan os.Signal, 1)
	signal.Notify(stop, syscall.SIGTERM, os.Interrupt)
	<-stop
	_ = listener.Close()
	quit()
	return 0
}

// ownDir 数据目录必须是 root 自己的真目录，不能是别人放的链接。
func ownDir(dir string) error {
	if err := os.Mkdir(dir, 0o700); err != nil && !errors.Is(err, os.ErrExist) {
		return err
	}
	info, err := os.Lstat(dir)
	if err != nil {
		return err
	}
	if s, ok := info.Sys().(*syscall.Stat_t); !info.IsDir() || !ok || s.Uid != 0 {
		return errors.New(dir + " is not a directory owned by root")
	}
	return os.Chmod(dir, 0o700)
}

// testHooks 只在普通用户运行时有效，用来在不碰系统的情况下测试。
func testHooks(dir string) string {
	if v := os.Getenv("FLOW_SOCKET"); v != "" {
		coreSocket = v
	}
	if v := os.Getenv("FLOW_TEST_URL"); v != "" {
		testURL = v
	}
	if os.Getenv("FLOW_NO_PROXY_CHANGE") == "1" {
		setProxy, undoProxy = func(int, bool) error { return nil }, func() {}
	}
	if v := os.Getenv("FLOW_HOME"); v != "" {
		return v
	}
	return dir
}

// ---------- 谁能连 ----------

type peerKey struct{}

const nobody = -1

func peerOf(c net.Conn) int {
	unixConn, ok := c.(*net.UnixConn)
	if !ok {
		return nobody
	}
	raw, err := unixConn.SyscallConn()
	if err != nil {
		return nobody
	}
	uid := nobody
	_ = raw.Control(func(fd uintptr) {
		if cred, err := unix.GetsockoptXucred(int(fd), unix.SOL_LOCAL, unix.LOCAL_PEERCRED); err == nil {
			uid = int(cred.Uid)
		}
	})
	return uid
}

// allowed 只接受 root 和现在坐在电脑前的用户。每次请求都查，切换用户后旧连接也不行。
func allowed(uid int) bool {
	if uid == nobody {
		return false
	}
	if uid == 0 || os.Geteuid() != 0 && uid == os.Geteuid() {
		return true
	}
	info, err := os.Stat("/dev/console")
	if err != nil {
		return false
	}
	s, ok := info.Sys().(*syscall.Stat_t)
	return ok && s.Uid != 0 && int(s.Uid) == uid
}

func listenCore() (net.Listener, error) {
	if info, err := os.Lstat(coreSocket); err == nil {
		if info.Mode()&os.ModeSocket == 0 {
			return nil, errors.New(coreSocket + " is not a socket")
		}
		_ = os.Remove(coreSocket)
	}
	l, err := net.Listen("unix", coreSocket)
	if err != nil {
		return nil, err
	}
	// 谁都能连上，但 allowed 不认的一律拒绝。
	return l, os.Chmod(coreSocket, 0o666)
}

func serveCore(w http.ResponseWriter, r *http.Request) {
	uid, _ := r.Context().Value(peerKey{}).(int)
	if !allowed(uid) {
		http.Error(w, "forbidden", http.StatusForbidden)
		return
	}
	call, ok := strings.CutPrefix(r.URL.Path, "/api/")
	if !ok || r.Method != "POST" {
		http.NotFound(w, r)
		return
	}
	if call == "installer" {
		sendInstaller(w)
		return
	}
	body, _ := io.ReadAll(io.LimitReader(r.Body, maxBody*2))
	var args []json.RawMessage
	_ = json.Unmarshal(body, &args)
	_, _ = io.WriteString(w, coreAnswer(call, args))
}

// ---------- 比网页多出来的几个调用 ----------

type coreHello struct{ Version, Hash string }

// coreStatus 菜单栏要的那一点。不能用 state：那个会把提示取走，还会去查 IP。
type coreStatus struct {
	Phase, Via, Problem, Lang, Installer string
	Broken, Stay, Hinted                 bool
	Delay                                int
}

func coreAnswer(call string, args []json.RawMessage) string {
	switch call {
	case "hello":
		zh := yes(args)
		if zh != userZh.Swap(zh) || !exists(langFile()) {
			_ = writeFile(langFile(), []byte(map[bool]string{true: "zh", false: "en"}[zh]))
		}
		checkSometimes()
		return toJSON(coreHello{version, selfHash()})
	case "status":
		return toJSON(statusNow())
	case "toggle":
		on := !engine.isActive()
		engine.toggle()
		keep(on)
		return ""
	case "close":
		keep(false)
		if engine.isActive() {
			engine.toggle()
		}
		for end := time.Now().Add(9 * time.Second); engine.isActive() && time.Now().Before(end); {
			time.Sleep(50 * time.Millisecond)
		}
		return toJSON(!engine.isActive())
	case "hinted":
		edit(func(s *settings) { s.Hinted = true })
		return ""
	case "link":
		if p := findProfile(text(args, 0)); p != nil {
			return p.URL
		}
		return ""
	case "installerDone":
		installer.Store("")
		_ = os.Remove(filepath.Join(updateDir(), installerName))
		return ""
	case "paste", "copyLink", "night":
		return "" // 和桌面有关，窗口进程自己做
	}
	return answer(call, args)
}

func statusNow() coreStatus {
	s := get()
	out := coreStatus{Phase: "stopped", Stay: s.Stay, Hinted: s.Hinted, Lang: "en", Problem: engine.failure()}
	if chinese() {
		out.Lang = "zh"
	}
	out.Installer, _ = installer.Load().(string)
	switch {
	case engine.isRunning():
		out.Phase, out.Broken = "running", engine.is(func() bool { return engine.broken })
		if out.Via = s.Node; out.Via == "" {
			out.Via = engine.via()
		}
		if p := engine.find(out.Via); p != nil {
			out.Delay = int(p.delay.Load())
		}
	case engine.isActive():
		out.Phase = "pairing"
	}
	return out
}

// checkSometimes 打开窗口时才查新版本：后台进程开机就在，不能自己悄悄联网。
func checkSometimes() {
	last := lastCheck.Load()
	if now := time.Now().Unix(); get().AutoUpdate && now-last > 6*3600 && lastCheck.CompareAndSwap(last, now) {
		go func() {
			if _, err := checkUpdate(); err != nil {
				logLine("update " + err.Error())
			}
		}()
	}
}

func sendInstaller(w http.ResponseWriter) {
	file, err := os.Open(filepath.Join(updateDir(), installerName))
	if sum, _ := installer.Load().(string); sum == "" || err != nil {
		http.Error(w, "none", http.StatusNotFound)
		return
	}
	defer file.Close()
	_, _ = io.Copy(w, file)
}

// ---------- 意外退出后接上 ----------

// 正在运行时留一个记号，里面是这次开机的时刻。用户点停止、退出就删掉。
// 重启电脑后记号作废：不在用户没打开 Flow 的时候接管网络。

var (
	keepMu sync.Mutex
	kept   bool
)

func keptFile() string { return filepath.Join(home, "running") }
func langFile() string { return filepath.Join(home, "lang") }

func exists(path string) bool { _, err := os.Lstat(path); return err == nil }

func bootMark() string {
	at, err := unix.SysctlTimeval("kern.boottime")
	id, err2 := unix.Sysctl("kern.bootsessionuuid")
	if err2 == nil && id != "" {
		return id
	}
	if err != nil {
		return ""
	}
	return fmt.Sprint(at.Sec)
}

func wasRunning() bool {
	data, err := os.ReadFile(keptFile())
	now := bootMark()
	kept = err == nil && now != "" && string(data) == now
	if !kept {
		_ = os.Remove(keptFile())
	}
	return kept
}

func keep(on bool) {
	keepMu.Lock()
	defer keepMu.Unlock()
	kept = on
	if !on {
		_ = os.Remove(keptFile())
	} else if err := writeFile(keptFile(), []byte(bootMark())); err != nil {
		logLine("core " + err.Error())
	}
}

// watchKept 没连上、自己停下来的，也不用再接。
func watchKept() {
	for range time.Tick(time.Second) {
		keepMu.Lock()
		on := kept
		keepMu.Unlock()
		if on && !engine.isActive() {
			keep(false)
		}
	}
}

// ---------- 程序自己的校验值 ----------

// selfHash 两个进程是不是同一份程序，不一样就要重新安装。启动时的那份，之后文件被换掉也不变。
var selfHash = sync.OnceValue(func() string {
	path, err := os.Executable()
	if err != nil {
		return ""
	}
	sum, _ := hashFile(path)
	return sum
})

func hashFile(path string) (string, error) {
	file, err := os.Open(path)
	if err != nil {
		return "", err
	}
	defer file.Close()
	sum := sha256.New()
	if _, err = io.Copy(sum, file); err != nil {
		return "", err
	}
	return hex.EncodeToString(sum.Sum(nil)), nil
}
