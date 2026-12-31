package main

import (
	"log"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"strconv"
	"time"
	"unsafe"

	"github.com/jchv/go-webview2/pkg/edge"
	"github.com/jchv/go-webview2/webviewloader"
	"golang.org/x/sys/windows"
	"golang.org/x/sys/windows/registry"
)

// 窗口、托盘图标和退出时的收尾。界面放在系统自带的 WebView2 里。

var (
	user32   = windows.NewLazySystemDLL("user32.dll")
	kernel32 = windows.NewLazySystemDLL("kernel32.dll")
	shell32  = windows.NewLazySystemDLL("shell32.dll")
	dwmapi   = windows.NewLazySystemDLL("dwmapi.dll")
	gdi32    = windows.NewLazySystemDLL("gdi32.dll")

	registerClass   = user32.NewProc("RegisterClassExW")
	createWindow    = user32.NewProc("CreateWindowExW")
	defWindow       = user32.NewProc("DefWindowProcW")
	getMessage      = user32.NewProc("GetMessageW")
	translate       = user32.NewProc("TranslateMessage")
	dispatch        = user32.NewProc("DispatchMessageW")
	postMessage     = user32.NewProc("PostMessageW")
	registerMessage = user32.NewProc("RegisterWindowMessageW")
	findWindow      = user32.NewProc("FindWindowW")
	showWindow      = user32.NewProc("ShowWindow")
	isVisible       = user32.NewProc("IsWindowVisible")
	setForeground   = user32.NewProc("SetForegroundWindow")
	setWindowPos    = user32.NewProc("SetWindowPos")
	systemMetrics   = user32.NewProc("GetSystemMetrics")
	dpiForSystem    = user32.NewProc("GetDpiForSystem")
	dpiForWindow    = user32.NewProc("GetDpiForWindow")
	loadImage       = user32.NewProc("LoadImageW")
	loadCursor      = user32.NewProc("LoadCursorW")
	cursorPos       = user32.NewProc("GetCursorPos")
	messageBox      = user32.NewProc("MessageBoxW")
	openClipboard   = user32.NewProc("OpenClipboard")
	closeClipboard  = user32.NewProc("CloseClipboard")
	emptyClipboard  = user32.NewProc("EmptyClipboard")
	getClipboard    = user32.NewProc("GetClipboardData")
	setClipboard    = user32.NewProc("SetClipboardData")
	notifyIcon      = shell32.NewProc("Shell_NotifyIconW")
	shellExecute    = shell32.NewProc("ShellExecuteW")
	setAttribute    = dwmapi.NewProc("DwmSetWindowAttribute")
	solidBrush      = gdi32.NewProc("CreateSolidBrush")
	moduleHandle    = kernel32.NewProc("GetModuleHandleW")
	globalAlloc     = kernel32.NewProc("GlobalAlloc")
	globalLock      = kernel32.NewProc("GlobalLock")
	globalUnlock    = kernel32.NewProc("GlobalUnlock")
	globalFree      = kernel32.NewProc("GlobalFree")
	dllDirectories  = kernel32.NewProc("SetDefaultDllDirectories")
	moveMemory      = kernel32.NewProc("RtlMoveMemory")
	stringLength    = kernel32.NewProc("lstrlenW")
	uiLanguage      = kernel32.NewProc("GetUserDefaultUILanguage")
)

const (
	className = "FlowMainWindow"

	wmDestroy         = 0x0002
	wmMove            = 0x0003
	wmSize            = 0x0005
	wmClose           = 0x0010
	wmQueryEndSession = 0x0011
	wmEndSession      = 0x0016
	wmGetMinMaxInfo   = 0x0024
	wmPowerBroadcast  = 0x0218
	wmDpiChanged      = 0x02E0
	wmLeftUp          = 0x0202
	wmRightUp         = 0x0205
	wmTray            = 0x8001
	wmShowMe          = 0x8002
	wmQuitNow         = 0x8003

	menuOpen, menuToggle, menuQuit = 1, 2, 3
)

type point struct{ X, Y int32 }
type rect struct{ Left, Top, Right, Bottom int32 }

type windowClass struct {
	Size, Style                        uint32
	Proc                               uintptr
	ClassExtra, WindowExtra            int32
	Instance, Icon, Cursor, Background windows.Handle
	Menu, Name                         *uint16
	SmallIcon                          windows.Handle
}

type message struct {
	Window         uintptr
	Message        uint32
	WParam, LParam uintptr
	Time           uint32
	Point          point
	Private        uint32
}

type trayData struct {
	Size            uint32
	Window          uintptr
	ID, Flags, Call uint32
	Icon            windows.Handle
	Tip             [128]uint16
	State, Mask     uint32
	Info            [256]uint16
	Version         uint32
	InfoTitle       [64]uint16
	InfoFlags       uint32
	GUID            windows.GUID
	BalloonIcon     windows.Handle
}

type minMax struct{ Reserved, MaxSize, MaxPosition, MinTrack, MaxTrack point }

var (
	window         uintptr
	view           *edge.Chromium
	page           string
	icon, small    windows.Handle
	taskbarCreated uintptr
)

func u16(s string) *uint16 { p, _ := windows.UTF16PtrFromString(s); return p }

func tell(text string) {
	_, _, _ = messageBox.Call(window, uintptr(unsafe.Pointer(u16(text))), uintptr(unsafe.Pointer(u16("Flow"))), 0x30)
}

func main() {
	runtime.LockOSThread()
	// 只从系统目录和程序自己的目录加载 DLL。
	_, _, _ = dllDirectories.Call(0x1000)

	quitting := len(os.Args) > 1 && os.Args[1] == "--quit"
	mutex, err := windows.CreateMutex(nil, false, u16("Local\\FlowSingleInstance"))
	if err == windows.ERROR_ALREADY_EXISTS || quitting {
		callOther(quitting, mutex)
		return
	}

	base, err := windows.KnownFolderPath(windows.FOLDERID_LocalAppData, 0)
	if err != nil {
		tell(err.Error())
		return
	}
	if page, err = boot(filepath.Join(base, "Flow")); err != nil {
		tell(t("Flow 打不开：", "Flow could not start: ") + err.Error())
		return
	}
	log.SetOutput(lineWriter{})
	// 上次更新用过的安装包，等安装程序退出后删掉。
	time.AfterFunc(20*time.Second, func() { _ = os.Remove(filepath.Join(updateDir(), "Flow-Setup.exe")) })
	open()

	var m message
	for {
		r, _, _ := getMessage.Call(uintptr(unsafe.Pointer(&m)), 0, 0, 0)
		if int32(r) <= 0 {
			break
		}
		_, _, _ = translate.Call(uintptr(unsafe.Pointer(&m)))
		_, _, _ = dispatch.Call(uintptr(unsafe.Pointer(&m)))
	}
	quit()
}

type lineWriter struct{}

func (lineWriter) Write(b []byte) (int, error) { logLine("window " + string(b)); return len(b), nil }

// callOther 已经有一个在运行：让它把窗口拿到前面，或者（安装程序要换文件时）让它收尾退出。
func callOther(stop bool, mutex windows.Handle) {
	name := uintptr(unsafe.Pointer(u16(className)))
	other, _, _ := findWindow.Call(name, 0)
	if other == 0 {
		return
	}
	if !stop {
		_, _, _ = setForeground.Call(other)
		_, _, _ = postMessage.Call(other, wmShowMe, 0, 0)
		return
	}
	_, _, _ = postMessage.Call(other, wmQuitNow, 0, 0)
	for i := 0; i < 100; i++ {
		if left, _, _ := findWindow.Call(name, 0); left == 0 {
			return
		}
		time.Sleep(100 * time.Millisecond)
	}
	_ = mutex
}

func open() {
	instance, _, _ := moduleHandle.Call(0)
	load := func(size int) windows.Handle {
		h, _, _ := loadImage.Call(instance, 1, 1, uintptr(size), uintptr(size), 0)
		return windows.Handle(h)
	}
	metric := func(n int) int { v, _, _ := systemMetrics.Call(uintptr(n)); return int(int32(v)) }
	icon, small = load(metric(11)), load(metric(49))
	cursor, _, _ := loadCursor.Call(0, 32512)
	// 网页画出来之前先露出的底色，要和界面一致，不然深色时会闪一下白。
	back, web := uintptr(0xf1edee), "FFEEEDF1"
	if dark() {
		back, web = 0x161312, "FF121316"
	}
	_ = os.Setenv("WEBVIEW2_DEFAULT_BACKGROUND_COLOR", web)
	brush, _, _ := solidBrush.Call(back)
	created, _, _ := registerMessage.Call(uintptr(unsafe.Pointer(u16("TaskbarCreated"))))
	taskbarCreated = created

	class := windowClass{Proc: windows.NewCallback(windowProc), Instance: windows.Handle(instance), Icon: icon, SmallIcon: small,
		Cursor: windows.Handle(cursor), Background: windows.Handle(brush), Name: u16(className)}
	class.Size = uint32(unsafe.Sizeof(class))
	_, _, _ = registerClass.Call(uintptr(unsafe.Pointer(&class)))

	dpi, _, _ := dpiForSystem.Call()
	if dpi == 0 {
		dpi = 96
	}
	width, height := 1060*int(dpi)/96, 720*int(dpi)/96
	if room := metric(1) - 90*int(dpi)/96; height > room {
		height = room
	}
	left, top := (metric(0)-width)/2, (metric(1)-height)/2-20*int(dpi)/96
	if top < 0 {
		top = 0
	}
	window, _, _ = createWindow.Call(0, uintptr(unsafe.Pointer(u16(className))), uintptr(unsafe.Pointer(u16("Flow"))), 0x00CF0000,
		uintptr(left), uintptr(top), uintptr(width), uintptr(height), 0, 0, instance, 0)
	tray(0, "", "")
	go watchTray()
	paintTitle(dark())
	show()
}

// show 拿到前面。第一次会创建网页。
func show() {
	if view == nil && !openView() {
		openEdge()
		return
	}
	_, _, _ = showWindow.Call(window, 9)
	_, _, _ = setForeground.Call(window)
	_ = view.Show()
	view.Resize()
	view.Focus()
}

// openView 用系统的 WebView2。没装，或者上次创建时出过错，就返回 false，改用 Edge 的应用窗口。
func openView() bool {
	mark := filepath.Join(home, "webview.try")
	if _, err := os.Stat(mark); err == nil {
		_ = os.Remove(mark)
		logLine("window WebView2 failed last time, using Edge")
		return false
	}
	if found, err := webviewloader.GetInstalledVersion(); err != nil || found == "" {
		logLine("window no WebView2 runtime")
		return false
	}
	_ = os.WriteFile(mark, nil, 0o600)
	defer os.Remove(mark)
	_, _, _ = showWindow.Call(window, 5)
	c := edge.NewChromium()
	c.DataPath = filepath.Join(home, "webview")
	if !c.Embed(window) {
		_, _, _ = showWindow.Call(window, 0)
		return false
	}
	view = c
	if s, err := c.GetSettings(); err == nil {
		_ = s.PutAreDevToolsEnabled(false)
		_ = s.PutIsStatusBarEnabled(false)
		_ = s.PutIsZoomControlEnabled(false)
	}
	c.Resize()
	c.Navigate(page)
	return true
}

func openEdge() {
	k, err := registry.OpenKey(registry.LOCAL_MACHINE, `SOFTWARE\Microsoft\Windows\CurrentVersion\App Paths\msedge.exe`, registry.QUERY_VALUE)
	if err == nil {
		path, _, readErr := k.GetStringValue("")
		_ = k.Close()
		if readErr == nil && exec.Command(path, "--app="+page, "--user-data-dir="+filepath.Join(home, "edge"), "--window-size=1060,720", "--no-first-run").Start() == nil {
			return
		}
	}
	_, _, _ = shellExecute.Call(0, uintptr(unsafe.Pointer(u16("open"))), uintptr(unsafe.Pointer(u16(page))), 0, 0, 1)
}

func windowProc(h uintptr, m uint32, w, l uintptr) uintptr {
	switch m {
	case wmSize:
		if view != nil {
			if w == 1 {
				_ = view.Hide()
			} else {
				_ = view.Show()
				view.Resize()
			}
		}
	case wmMove:
		if view != nil {
			_ = view.NotifyParentWindowPositionChanged()
		}
	case wmGetMinMaxInfo:
		dpi, _, _ := dpiForWindow.Call(h)
		if dpi == 0 {
			dpi = 96
		}
		var info minMax
		size := unsafe.Sizeof(info)
		_, _, _ = moveMemory.Call(uintptr(unsafe.Pointer(&info)), l, size)
		info.MinTrack = point{int32(370 * dpi / 96), int32(560 * dpi / 96)}
		_, _, _ = moveMemory.Call(l, uintptr(unsafe.Pointer(&info)), size)
		return 0
	case wmDpiChanged:
		var r rect
		_, _, _ = moveMemory.Call(uintptr(unsafe.Pointer(&r)), l, unsafe.Sizeof(r))
		_, _, _ = setWindowPos.Call(h, 0, uintptr(r.Left), uintptr(r.Top), uintptr(r.Right-r.Left), uintptr(r.Bottom-r.Top), 0x14)
		return 0
	case wmClose:
		// 关窗口只是收到托盘，代理不断。用户在设置里关掉「后台运行」时才真的退出。
		if !get().Stay {
			_, _, _ = postMessage.Call(h, wmQuitNow, 0, 0)
			return 0
		}
		if view != nil {
			_ = view.Hide()
		}
		_, _, _ = showWindow.Call(h, 0)
		if !get().Hinted {
			edit(func(s *settings) { s.Hinted = true })
			tray(1, t("Flow 还在运行", "Flow is still running"), t("点右下角的图标可以打开，右键可以停止或退出", "Click the tray icon to open it, or right-click to stop or quit"))
		}
		return 0
	case wmTray:
		switch l {
		case wmLeftUp:
			show()
		case wmRightUp:
			menu()
		}
		return 0
	case wmShowMe:
		show()
		return 0
	case wmQueryEndSession:
		return 1
	case wmEndSession:
		if w != 0 {
			tray(2, "", "")
			quit()
		}
		return 0
	case wmQuitNow:
		tray(2, "", "")
		quit()
		return 0
	case wmPowerBroadcast:
		if w == 0x12 {
			go engine.wake()
		}
		return 1
	case wmDestroy:
		return 0
	}
	if m != 0 && uintptr(m) == taskbarCreated {
		tray(0, "", "")
		return 0
	}
	r, _, _ := defWindow.Call(h, uintptr(m), w, l)
	return r
}

// trayTip 鼠标停在托盘图标上时显示的状态。
func trayTip() string {
	switch {
	case engine.is(func() bool { return engine.running && engine.broken }):
		return t("Flow · 链路中断，正在挡住流量", "Flow · Disconnected, blocking traffic")
	case engine.isRunning():
		name := get().Node
		if name == "" {
			name = engine.via()
		}
		tip := t("Flow · 运行中", "Flow · Running")
		if p := engine.find(name); p != nil && p.delay.Load() > 0 {
			tip += "\n" + p.name + "  " + strconv.Itoa(int(p.delay.Load())) + " ms"
		}
		return tip
	case engine.isActive():
		return t("Flow · 正在配对", "Flow · Testing routes")
	}
	return t("Flow · 已停止", "Flow · Stopped")
}

// watchTray 更新托盘上的状态。窗口收起来时，链路断了、恢复了、没连上各通知一次。
func watchTray() {
	last, down, failure := "", false, ""
	for range time.Tick(2 * time.Second) {
		title, text := "", ""
		now := engine.is(func() bool { return engine.running && engine.broken })
		if visible, _, _ := isVisible.Call(window); visible == 0 && now != down {
			if now {
				title, text = t("链路断了", "Connection dropped"), t("正在挡住流量，恢复后会自动接上", "Traffic is blocked until the connection recovers")
			} else if engine.isRunning() {
				title, text = t("链路恢复了", "Connection restored"), t("流量照常走代理", "Traffic is going through the proxy again")
			}
		}
		down = now
		why := engine.failure()
		if visible, _, _ := isVisible.Call(window); visible == 0 && why != "" && why != failure {
			title, text = t("没有连上", "Could not connect"), why
		}
		failure = why
		if popup.window != 0 {
			_, _, _ = postMessage.Call(popup.window, wmRefresh, 0, 0)
		}
		if tip := trayTip(); tip != last || text != "" {
			last = tip
			tray(1, title, text)
		}
	}
}

// tray 0 添加，1 修改（可以带一条通知），2 删除。
func tray(what uintptr, title, text string) {
	d := trayData{Window: window, ID: 1, Flags: 1 | 2 | 4, Call: wmTray, Icon: small}
	d.Size = uint32(unsafe.Sizeof(d))
	copy(d.Tip[:127], windows.StringToUTF16(trayTip()))
	if text != "" {
		d.Flags |= 0x10
		d.InfoFlags = 1
		copy(d.InfoTitle[:63], windows.StringToUTF16(title))
		copy(d.Info[:255], windows.StringToUTF16(text))
	}
	_, _, _ = notifyIcon.Call(what, uintptr(unsafe.Pointer(&d)))
}

// ---------- 和系统打交道 ----------

func systemChinese() bool {
	id, _, _ := uiLanguage.Call()
	return id&0x3ff == 4
}

func systemDark() bool {
	k, err := registry.OpenKey(registry.CURRENT_USER, `Software\Microsoft\Windows\CurrentVersion\Themes\Personalize`, registry.QUERY_VALUE)
	if err != nil {
		return false
	}
	defer k.Close()
	light, _, err := k.GetIntegerValue("AppsUseLightTheme")
	return err == nil && light == 0
}

// paintTitle 标题栏的深浅色跟界面一致。颜色只有 Windows 11 支持。
func paintTitle(dark bool) {
	on, back, ink := uint32(0), uint32(0xf1edee), uint32(0x1f1b1b)
	if dark {
		on, back, ink = 1, 0x161312, 0xf4f0f1
	}
	for id, v := range map[uintptr]*uint32{20: &on, 35: &back, 36: &ink} {
		_, _, _ = setAttribute.Call(window, id, uintptr(unsafe.Pointer(v)), 4)
	}
}

func withClipboard(use func()) bool {
	runtime.LockOSThread()
	defer runtime.UnlockOSThread()
	for i := 0; i < 10; i++ {
		if ok, _, _ := openClipboard.Call(0); ok != 0 {
			use()
			_, _, _ = closeClipboard.Call()
			return true
		}
		time.Sleep(20 * time.Millisecond)
	}
	return false
}

func readClipboard() (text string) {
	withClipboard(func() {
		h, _, _ := getClipboard.Call(13)
		if h == 0 {
			return
		}
		p, _, _ := globalLock.Call(h)
		if p == 0 {
			return
		}
		n, _, _ := stringLength.Call(p)
		if n > 0 {
			buffer := make([]uint16, n)
			_, _, _ = moveMemory.Call(uintptr(unsafe.Pointer(&buffer[0])), p, n*2)
			text = windows.UTF16ToString(buffer)
		}
		_, _, _ = globalUnlock.Call(h)
	})
	return text
}

func writeClipboard(text string) (ok bool) {
	data, err := windows.UTF16FromString(text)
	if err != nil {
		return false
	}
	withClipboard(func() {
		h, _, _ := globalAlloc.Call(2, uintptr(len(data)*2))
		if h == 0 {
			return
		}
		p, _, _ := globalLock.Call(h)
		_, _, _ = moveMemory.Call(p, uintptr(unsafe.Pointer(&data[0])), uintptr(len(data)*2))
		_, _, _ = globalUnlock.Call(h)
		_, _, _ = emptyClipboard.Call()
		if r, _, _ := setClipboard.Call(13, h); r != 0 {
			ok = true
		} else {
			_, _, _ = globalFree.Call(h)
		}
	})
	return ok
}

// updateDir 安装包下载到程序目录：那里只有管理员能写，核对之后不会被换掉。
func updateDir() string {
	exe, err := os.Executable()
	if err != nil {
		return home
	}
	return filepath.Dir(exe)
}

func runInstaller(path string) error { return exec.Command(path).Start() }
