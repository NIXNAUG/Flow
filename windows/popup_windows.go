package main

import (
	"bytes"
	"image"
	"image/png"
	"math"
	"strconv"
	"unsafe"

	"golang.org/x/sys/windows"
)

// 托盘图标的右键面板。系统自带的菜单样式太旧，这里自己画：圆角、阴影、图标、当前状态，跟随深浅色。

var (
	updateLayered   = user32.NewProc("UpdateLayeredWindow")
	monitorAt       = user32.NewProc("MonitorFromPoint")
	monitorInfo     = user32.NewProc("GetMonitorInfoW")
	dpiForMonitor   = windows.NewLazySystemDLL("shcore.dll").NewProc("GetDpiForMonitor")
	trackMouse      = user32.NewProc("TrackMouseEvent")
	setTimer        = user32.NewProc("SetTimer")
	killTimer       = user32.NewProc("KillTimer")
	compatibleDC    = gdi32.NewProc("CreateCompatibleDC")
	deleteDC        = gdi32.NewProc("DeleteDC")
	dibSection      = gdi32.NewProc("CreateDIBSection")
	selectObject    = gdi32.NewProc("SelectObject")
	deleteObject    = gdi32.NewProc("DeleteObject")
	createFont      = gdi32.NewProc("CreateFontW")
	setTextColor    = gdi32.NewProc("SetTextColor")
	setBackgroundMd = gdi32.NewProc("SetBkMode")
	gdiFlush        = gdi32.NewProc("GdiFlush")
	drawText        = user32.NewProc("DrawTextW")
)

const (
	popupClass = "FlowTrayPanel"

	wmActivate   = 0x0006
	wmKeyDown    = 0x0100
	wmTimer      = 0x0113
	wmMouseMove  = 0x0200
	wmMouseLeave = 0x02A3
	wmRefresh    = 0x8004

	popupWidth, popupMargin = 236.0, 22.0
	popupHead, popupItem    = 62.0, 38.0
	popupSteps              = 7
)

// 图标画在 24×24 的格子里，和界面上的是同一套。
type stroke []float64

var (
	iconOpen  = []stroke{{7, 4, 17, 4, 18.5, 4.4, 19.6, 5.5, 20, 7, 20, 17, 19.6, 18.5, 18.5, 19.6, 17, 20, 7, 20, 5.5, 19.6, 4.4, 18.5, 4, 17, 4, 7, 4.4, 5.5, 5.5, 4.4, 7, 4}, {4, 9.2, 20, 9.2}}
	iconStart = []stroke{{8, 5.6, 18.4, 12, 8, 18.4, 8, 5.6}}
	iconStop  = []stroke{{8.5, 6, 8.5, 18}, {15.5, 6, 15.5, 18}}
	iconQuit  = []stroke{{13.5, 4, 7, 4, 5.4, 4.6, 5, 6, 5, 18, 5.4, 19.4, 7, 20, 13.5, 20}, {10.5, 12, 20, 12}, {16.4, 8.2, 20, 12, 16.4, 15.8}}
)

type popupRow struct {
	id   int
	icon []stroke
	text string
	line bool // 上面有一条分隔线
	top  float64
}

type popupPanel struct {
	window uintptr
	scale  float64
	x, y   int
	rows   []popupRow
	hover  int
	step   int
	dark   bool
	inside bool
	mouse  point   // 上次鼠标在屏幕上的位置
	keys   bool    // 现在这行是用键盘选的
	back   *canvas // 阴影和底板，只画一次
}

var popup popupPanel

type trackEvent struct {
	Size, Flags uint32
	Window      uintptr
	Hover       uint32
}

type monitor struct {
	Size       uint32
	Full, Work rect
	Flags      uint32
}

func menu() {
	p := &popup
	if p.window == 0 {
		instance, _, _ := moduleHandle.Call(0)
		cursor, _, _ := loadCursor.Call(0, 32512)
		class := windowClass{Proc: windows.NewCallback(popupProc), Instance: windows.Handle(instance), Icon: icon, Cursor: windows.Handle(cursor), Name: u16(popupClass)}
		class.Size = uint32(unsafe.Sizeof(class))
		_, _, _ = registerClass.Call(uintptr(unsafe.Pointer(&class)))
		// 置顶、不进任务栏、逐像素透明。
		p.window, _, _ = createWindow.Call(0x80088, uintptr(unsafe.Pointer(u16(popupClass))), uintptr(unsafe.Pointer(u16("Flow"))), 0x80000000, 0, 0, 0, 0, 0, 0, instance, 0)
		if p.window == 0 {
			return
		}
	}
	var at point
	_, _, _ = cursorPos.Call(uintptr(unsafe.Pointer(&at)))
	screen, _, _ := monitorAt.Call(uintptr(uint32(at.X))|uintptr(uint32(at.Y))<<32, 2)
	info := monitor{}
	info.Size = uint32(unsafe.Sizeof(info))
	_, _, _ = monitorInfo.Call(screen, uintptr(unsafe.Pointer(&info)))
	dx, dy := uint32(96), uint32(96)
	if dpiForMonitor.Find() == nil {
		_, _, _ = dpiForMonitor.Call(screen, 0, uintptr(unsafe.Pointer(&dx)), uintptr(unsafe.Pointer(&dy)))
	}
	p.scale, p.hover, p.step, p.inside, p.mouse, p.keys, p.back = float64(dx)/96, -1, 0, false, at, false, nil
	p.dark = get().Theme == "dark" || get().Theme == "" && systemDark()
	p.build()

	// 放在鼠标上方，水平居中，不超出屏幕，也不压住任务栏。
	w, h := p.size()
	edge := int(popupMargin*p.scale) - int(8*p.scale)
	clamp := func(v, low, high int) int { return max(low, min(v, high)) }
	p.x = clamp(int(at.X)-w/2, int(info.Work.Left)-edge, int(info.Work.Right)-w+edge)
	p.y = clamp(int(at.Y)-h+edge, int(info.Work.Top)-edge, int(info.Work.Bottom)-h+edge)
	p.paint()
	_, _, _ = showWindow.Call(p.window, 5)
	_, _, _ = setForeground.Call(p.window)
	_, _, _ = setTimer.Call(p.window, 1, 15, 0)
}

func (p *popupPanel) build() {
	p.rows = []popupRow{{id: menuOpen, icon: iconOpen, text: t("打开主界面", "Open Flow")}}
	if engine.isActive() {
		p.rows = append(p.rows, popupRow{id: menuToggle, icon: iconStop, text: t("停止代理", "Stop proxy")})
	} else {
		p.rows = append(p.rows, popupRow{id: menuToggle, icon: iconStart, text: t("启动代理", "Start proxy")})
	}
	p.rows = append(p.rows, popupRow{id: menuQuit, icon: iconQuit, text: t("退出", "Quit"), line: true})
	top := popupMargin + popupHead + 6
	for i := range p.rows {
		if p.rows[i].line {
			top += 11
		}
		p.rows[i].top = top
		top += popupItem
	}
}

func (p *popupPanel) height() float64 { return p.rows[len(p.rows)-1].top + popupItem + 6 - popupMargin }

func (p *popupPanel) size() (int, int) {
	return int(math.Ceil((popupWidth + 2*popupMargin) * p.scale)), int(math.Ceil((p.height() + 2*popupMargin) * p.scale))
}

func (p *popupPanel) hide() {
	_, _, _ = killTimer.Call(p.window, 1)
	_, _, _ = showWindow.Call(p.window, 0)
}

func (p *popupPanel) at(l uintptr) int {
	x, y := float64(int16(l))/p.scale, float64(int16(l>>16))/p.scale
	for i, r := range p.rows {
		if x >= popupMargin && x < popupMargin+popupWidth && y >= r.top && y < r.top+popupItem {
			return i
		}
	}
	return -1
}

func (p *popupPanel) choose(i int) {
	if i < 0 || i >= len(p.rows) {
		return
	}
	p.hide()
	switch p.rows[i].id {
	case menuOpen:
		show()
	case menuToggle:
		engine.toggle()
	case menuQuit:
		_, _, _ = postMessage.Call(window, wmQuitNow, 0, 0)
	}
}

func popupProc(h uintptr, m uint32, w, l uintptr) uintptr {
	p := &popup
	switch m {
	case wmActivate:
		if w&0xffff == 0 && p.window != 0 {
			p.hide()
		}
		return 0
	case wmMouseMove:
		if !p.inside {
			p.inside = true
			e := trackEvent{Flags: 2, Window: h}
			e.Size = uint32(unsafe.Sizeof(e))
			_, _, _ = trackMouse.Call(uintptr(unsafe.Pointer(&e)))
		}
		// 面板出现、重画时系统会补一条「鼠标移动」，鼠标没真动就不算，免得冲掉键盘选中的那行。
		var now point
		_, _, _ = cursorPos.Call(uintptr(unsafe.Pointer(&now)))
		if now == p.mouse {
			return 0
		}
		p.mouse, p.keys = now, false
		if i := p.at(l); i != p.hover {
			p.hover = i
			p.paint()
		}
		return 0
	case wmMouseLeave:
		p.inside = false
		if p.hover != -1 && !p.keys {
			p.hover = -1
			p.paint()
		}
		return 0
	case wmLeftUp:
		p.choose(p.at(l))
		return 0
	case wmKeyDown:
		n := len(p.rows)
		p.keys = true
		switch w {
		case 0x1b:
			p.hide()
		case 0x26:
			p.hover = (max(p.hover, 0) + n - 1) % n
			p.paint()
		case 0x28:
			p.hover = (p.hover + 1) % n
			p.paint()
		case 0x0d, 0x20:
			p.choose(p.hover)
		}
		return 0
	case wmTimer:
		if p.step++; p.step >= popupSteps {
			_, _, _ = killTimer.Call(h, 1)
		}
		p.paint()
		return 0
	case wmRefresh:
		if visible, _, _ := isVisible.Call(h); visible != 0 {
			p.build()
			p.paint()
		}
		return 0
	}
	r, _, _ := defWindow.Call(h, uintptr(m), w, l)
	return r
}

// state 面板上方的状态：圆点颜色和一行字。
func (p *popupPanel) state() (uint32, string) {
	if engine.is(func() bool { return engine.running && engine.broken }) {
		return 0xff453a, t("链路中断，正在挡住流量", "Disconnected, traffic blocked")
	}
	if engine.isRunning() {
		name := get().Node
		if name == "" {
			name = engine.via()
		}
		text := t("运行中", "Running")
		if pair := engine.find(name); pair != nil {
			if d := pair.delay.Load(); d > 0 {
				text += " · " + strconv.Itoa(int(d)) + " ms"
			}
			text += " · " + pair.name
		}
		return 0x30d158, text
	}
	if engine.isActive() {
		return 0xff9f0a, t("正在配对", "Testing routes")
	}
	return 0x9a9ba3, t("已停止", "Stopped")
}

func (p *popupPanel) paint() {
	card, sub, ink, dim, line := uint32(0xfbfafc), uint32(0xecebf0), uint32(0x1b1b1f), uint32(0x5d5e66), uint32(0xe3e2e8)
	if p.dark {
		card, sub, ink, dim, line = 0x26272c, 0x35363d, 0xf1f0f4, 0xb3b4bd, 0x3a3b41
	}
	w, h := p.size()
	s, high := p.scale, p.height()
	if p.back == nil || p.back.h != h {
		c := newCanvas(w, h)
		deep := 0.20
		if p.dark {
			deep = 0.45
		}
		c.shadow(popupMargin*s, (popupMargin+5)*s, popupWidth*s, high*s, 18*s, 18*s, deep)
		// 一圈很浅的边，白底上也看得清轮廓。
		edge := uint32(0xd9d8de)
		if p.dark {
			edge = 0x3d3e45
		}
		c.box(popupMargin*s-1, popupMargin*s-1, popupWidth*s+2, high*s+2, 18*s+1, edge)
		c.box(popupMargin*s, popupMargin*s, popupWidth*s, high*s, 18*s, card)
		c.picture(logo(), (popupMargin+14)*s, (popupMargin+13)*s, 36*s)
		p.back = c
	}
	c := &canvas{w, h, append([]byte(nil), p.back.px...)}
	left := popupMargin + 60
	c.text(left*s, (popupMargin+12)*s, (popupWidth-74)*s, 20*s, "Flow", 15*s, true, ink, card)
	dot, state := p.state()
	c.box(left*s, (popupMargin+38)*s, 8*s, 8*s, 4*s, dot)
	c.text((left+14)*s, (popupMargin+33)*s, (popupWidth-88)*s, 18*s, state, 12*s, false, dim, card)
	c.box((popupMargin+14)*s, math.Round((popupMargin+popupHead)*s), (popupWidth-28)*s, math.Max(1, math.Round(s)), 0, line)
	for i, r := range p.rows {
		if r.line {
			c.box((popupMargin+14)*s, math.Round((r.top-6)*s), (popupWidth-28)*s, math.Max(1, math.Round(s)), 0, line)
		}
		back := card
		if i == p.hover {
			back = sub
			c.box((popupMargin+6)*s, r.top*s, (popupWidth-12)*s, popupItem*s, 12*s, back)
		}
		tint := ink
		if r.id == menuQuit && i == p.hover {
			tint = 0xd23b2e
			if p.dark {
				tint = 0xff9a8f
			}
		}
		c.icon(r.icon, (popupMargin+18)*s, (r.top+popupItem/2-10)*s, 20*s, 1.8*20*s/24, tint)
		c.text((popupMargin+50)*s, r.top*s, (popupWidth-64)*s, popupItem*s, r.text, 14*s, false, tint, back)
	}
	// 打开时淡入，同时往上走几个像素。
	part := math.Min(1, float64(p.step+1)/popupSteps)
	part = 1 - (1-part)*(1-part)
	c.show(p.window, p.x, p.y+int((1-part)*10*s), byte(255*part))
}

// ---------- 画图 ----------

// canvas 是 BGRA，颜色已经乘过透明度，正好是系统要的格式。
type canvas struct {
	w, h int
	px   []byte
}

func newCanvas(w, h int) *canvas { return &canvas{w, h, make([]byte, w*h*4)} }

func (c *canvas) blend(x, y int, color uint32, a float64) {
	if a <= 0 || x < 0 || y < 0 || x >= c.w || y >= c.h {
		return
	}
	a = math.Min(a, 1)
	d := c.px[(y*c.w+x)*4:][:4]
	for i, v := range [4]float64{float64(color & 255), float64(color >> 8 & 255), float64(color >> 16 & 255), 255} {
		d[i] = byte(v*a + float64(d[i])*(1-a) + .5)
	}
}

// away 点到圆角矩形边的距离，里面是负的。
func away(px, py, x, y, w, h, r float64) float64 {
	dx, dy := math.Abs(px-x-w/2)-w/2+r, math.Abs(py-y-h/2)-h/2+r
	return math.Hypot(math.Max(dx, 0), math.Max(dy, 0)) + math.Min(math.Max(dx, dy), 0) - r
}

func (c *canvas) box(x, y, w, h, r float64, color uint32) {
	for j := int(y) - 1; j <= int(y+h)+1; j++ {
		for i := int(x) - 1; i <= int(x+w)+1; i++ {
			c.blend(i, j, color, .5-away(float64(i)+.5, float64(j)+.5, x, y, w, h, r))
		}
	}
}

func (c *canvas) shadow(x, y, w, h, r, soft, deep float64) {
	for j := 0; j < c.h; j++ {
		for i := 0; i < c.w; i++ {
			v := 1 - (away(float64(i)+.5, float64(j)+.5, x, y, w, h, r)+soft*.35)/(soft*1.2)
			if v = math.Max(0, math.Min(v, 1)); v > 0 {
				c.blend(i, j, 0x0c0c1e, deep*v*v)
			}
		}
	}
}

func (c *canvas) icon(lines []stroke, x, y, size, width float64, color uint32) {
	k := size / 24
	for j := int(y) - 1; j <= int(y+size)+1; j++ {
		for i := int(x) - 1; i <= int(x+size)+1; i++ {
			px, py, near := float64(i)+.5-x, float64(j)+.5-y, math.Inf(1)
			for _, l := range lines {
				for n := 0; n+3 < len(l); n += 2 {
					ax, ay, bx, by := l[n]*k, l[n+1]*k, l[n+2]*k, l[n+3]*k
					vx, vy := bx-ax, by-ay
					f := math.Max(0, math.Min(1, ((px-ax)*vx+(py-ay)*vy)/(vx*vx+vy*vy)))
					near = math.Min(near, math.Hypot(px-ax-f*vx, py-ay-f*vy))
				}
			}
			c.blend(i, j, color, width/2-near+.5)
		}
	}
}

var logoImage image.Image

func logo() image.Image {
	if logoImage == nil {
		logoImage, _ = png.Decode(bytes.NewReader(iconPNG))
	}
	return logoImage
}

// picture 缩小着画：每个像素取原图对应一小块的平均值。
func (c *canvas) picture(m image.Image, x, y, size float64) {
	if m == nil {
		return
	}
	x, y, size = math.Round(x), math.Round(y), math.Round(size)
	b := m.Bounds()
	k := float64(b.Dx()) / size
	for j := 0; j < int(size); j++ {
		for i := 0; i < int(size); i++ {
			var sum [4]float64
			for v := 0; v < 4; v++ {
				for u := 0; u < 4; u++ {
					r, g, bl, a := m.At(b.Min.X+int((float64(i)+(float64(u)+.5)/4)*k), b.Min.Y+int((float64(j)+(float64(v)+.5)/4)*k)).RGBA()
					sum[0] += float64(bl)
					sum[1] += float64(g)
					sum[2] += float64(r)
					sum[3] += float64(a)
				}
			}
			d := c.px[((j+int(y))*c.w+i+int(x))*4:][:4]
			for n := range d {
				d[n] = byte(sum[n]/16/257 + float64(d[n])*(1-sum[3]/16/65535) + .5)
			}
		}
	}
}

type bitmapHeader struct {
	Size                   uint32
	Width, Height          int32
	Planes, Bits           uint16
	Compression, ImageSize uint32
	XPer, YPer             int32
	Used, Important        uint32
}

// surface 一块能让系统往上画的内存。
func surface(w, h int) (dc, bitmap uintptr, px []byte) {
	head := bitmapHeader{Width: int32(w), Height: int32(-h), Planes: 1, Bits: 32}
	head.Size = uint32(unsafe.Sizeof(head))
	var bits unsafe.Pointer
	dc, _, _ = compatibleDC.Call(0)
	bitmap, _, _ = dibSection.Call(dc, uintptr(unsafe.Pointer(&head)), 0, uintptr(unsafe.Pointer(&bits)), 0, 0)
	if bitmap == 0 || bits == nil {
		_, _, _ = deleteDC.Call(dc)
		return 0, 0, nil
	}
	return dc, bitmap, unsafe.Slice((*byte)(bits), w*h*4)
}

// text 让系统在同样的底色上写字，再贴回来，这样和别的程序里的字一样清楚。放不下的用省略号。
func (c *canvas) text(x, y, w, h float64, s string, size float64, bold bool, color, back uint32) {
	x0, y0, w0, h0 := int(math.Round(x)), int(math.Round(y)), int(w), int(h)
	dc, bitmap, px := surface(w0, h0)
	if px == nil {
		return
	}
	defer deleteDC.Call(dc)
	defer deleteObject.Call(bitmap)
	oldBitmap, _, _ := selectObject.Call(dc, bitmap)
	defer selectObject.Call(dc, oldBitmap)
	for i := 0; i < len(px); i += 4 {
		px[i], px[i+1], px[i+2] = byte(back), byte(back>>8), byte(back>>16)
	}
	weight, face := uintptr(400), "Microsoft YaHei UI"
	if bold {
		weight = 700
	}
	if !chinese() {
		face = "Segoe UI"
	}
	font, _, _ := createFont.Call(uintptr(-int(math.Round(size))), 0, 0, 0, weight, 0, 0, 0, 1, 0, 0, 5, 0, uintptr(unsafe.Pointer(u16(face))))
	defer deleteObject.Call(font)
	oldFont, _, _ := selectObject.Call(dc, font)
	defer selectObject.Call(dc, oldFont)
	_, _, _ = setBackgroundMd.Call(dc, 1)
	_, _, _ = setTextColor.Call(dc, uintptr(color&255<<16|color&0xff00|color>>16&255))
	area := rect{0, 0, int32(w0), int32(h0)}
	_, _, _ = drawText.Call(dc, uintptr(unsafe.Pointer(u16(s))), ^uintptr(0), uintptr(unsafe.Pointer(&area)), 0x8000|0x800|0x20|0x4)
	_, _, _ = gdiFlush.Call()
	for j := 0; j < h0; j++ {
		for i := 0; i < w0; i++ {
			from, to := (j*w0+i)*4, ((j+y0)*c.w+i+x0)*4
			c.px[to], c.px[to+1], c.px[to+2] = px[from], px[from+1], px[from+2]
		}
	}
}

func (c *canvas) show(target uintptr, x, y int, alpha byte) {
	dc, bitmap, px := surface(c.w, c.h)
	if px == nil {
		return
	}
	copy(px, c.px)
	old, _, _ := selectObject.Call(dc, bitmap)
	at, size, from := point{int32(x), int32(y)}, point{int32(c.w), int32(c.h)}, point{}
	mix := uint32(alpha)<<16 | 1<<24
	_, _, _ = updateLayered.Call(target, 0, uintptr(unsafe.Pointer(&at)), uintptr(unsafe.Pointer(&size)), dc, uintptr(unsafe.Pointer(&from)), 0, uintptr(unsafe.Pointer(&mix)), 2)
	_, _, _ = selectObject.Call(dc, old)
	_, _, _ = deleteObject.Call(bitmap)
	_, _, _ = deleteDC.Call(dc)
}
