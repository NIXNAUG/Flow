package main

import (
	"encoding/binary"
	"errors"
	"fmt"
	"net"
	"net/netip"
	"os"
	"runtime"
	"slices"
	"strings"
	"sync"
	"time"
	"unsafe"

	"golang.org/x/sys/windows"
)

// Windows 筛选平台（WFP），防火墙软件和 VPN 都用它。规则是动态的：Flow 退出或崩溃，系统自动删掉，
// 不会留下上不了网的电脑，也不碰「Windows 防火墙」里的设置。
//
// 虚拟网卡自己也加了一组规则（sing-tun 的 strict-route），只拦 IPv6 和 DNS。这里另加一组，
// 两组里只要有一组说拦就会拦。

var (
	fwpuclnt      = windows.NewLazySystemDLL("fwpuclnt.dll")
	iphlpapi      = windows.NewLazySystemDLL("iphlpapi.dll")
	fwpOpen       = fwpuclnt.NewProc("FwpmEngineOpen0")
	fwpClose      = fwpuclnt.NewProc("FwpmEngineClose0")
	fwpAddLayer   = fwpuclnt.NewProc("FwpmSubLayerAdd0")
	fwpGetLayer   = fwpuclnt.NewProc("FwpmSubLayerGetByKey0")
	fwpAddFilter  = fwpuclnt.NewProc("FwpmFilterAdd0")
	fwpAppID      = fwpuclnt.NewProc("FwpmGetAppIdFromFileName0")
	fwpFree       = fwpuclnt.NewProc("FwpmFreeMemory0")
	indexToLuid   = iphlpapi.NewProc("ConvertInterfaceIndexToLuid")
	getTCPTable   = iphlpapi.NewProc("GetExtendedTcpTable")
	setTCPEntry   = iphlpapi.NewProc("SetTcpEntry")
	shieldDisplay = "Flow"
)

// 下面的结构和 fwpmtypes.h、fwptypes.h 里的一样，64 位。大小不对就编译不过。
type (
	fwpDisplay struct{ name, description *uint16 }
	fwpBlob    struct {
		size uint32
		data *byte
	}
	fwpValue struct {
		kind  uint32
		value uintptr
	}
	fwpSession struct {
		key         windows.GUID
		display     fwpDisplay
		flags, wait uint32
		process     uint32
		sid         *windows.SID
		user        *uint16
		kernel      int32
	}
	fwpSubLayer struct {
		key      windows.GUID
		display  fwpDisplay
		flags    uint32
		provider *windows.GUID
		data     fwpBlob
		weight   uint16
	}
	fwpCondition struct {
		field windows.GUID
		match uint32
		value fwpValue
	}
	fwpAction struct {
		kind   uint32
		filter windows.GUID
	}
	fwpFilter struct {
		key        windows.GUID
		display    fwpDisplay
		flags      uint32
		provider   *windows.GUID
		data       fwpBlob
		layer, sub windows.GUID
		weight     fwpValue
		count      uint32
		conditions *fwpCondition
		action     fwpAction
		_          [4]byte
		context    windows.GUID
		reserved   *windows.GUID
		id         uint64
		effective  fwpValue
	}
	fwpNet4 struct{ address, mask uint32 }
	fwpNet6 struct {
		address [16]byte
		bits    uint8
	}
)

const (
	_ = uint(unsafe.Sizeof(fwpSession{})-72) + uint(72-unsafe.Sizeof(fwpSession{}))
	_ = uint(unsafe.Sizeof(fwpSubLayer{})-72) + uint(72-unsafe.Sizeof(fwpSubLayer{}))
	_ = uint(unsafe.Sizeof(fwpCondition{})-40) + uint(40-unsafe.Sizeof(fwpCondition{}))
	_ = uint(unsafe.Sizeof(fwpFilter{})-200) + uint(200-unsafe.Sizeof(fwpFilter{}))
)

const (
	fwpUint8, fwpUint16, fwpUint32, fwpUint64 = 1, 2, 3, 4
	fwpBlobType, fwpMask4, fwpMask6           = 12, 256, 257
	fwpEqual, fwpAnySet                       = 0, 7
	fwpBlock, fwpPermit                       = 0x1001, 0x1002
	fwpDynamic                                = 1
	fwpIsLoopback                             = 1
)

var (
	layerOut4      = windows.GUID{Data1: 0xc38d57d1, Data2: 0x05a7, Data3: 0x4c33, Data4: [8]byte{0x90, 0x4f, 0x7f, 0xbc, 0xee, 0xe6, 0x0e, 0x82}}
	layerOut6      = windows.GUID{Data1: 0x4a72393b, Data2: 0x319f, Data3: 0x44bc, Data4: [8]byte{0x84, 0xc3, 0xba, 0x54, 0xdc, 0xb3, 0xb6, 0xb4}}
	layerIn4       = windows.GUID{Data1: 0xe1cd9fe7, Data2: 0xf4b5, Data3: 0x4273, Data4: [8]byte{0x96, 0xc0, 0x59, 0x2e, 0x48, 0x7b, 0x86, 0x50}}
	layerIn6       = windows.GUID{Data1: 0xa3b42c97, Data2: 0x9f04, Data3: 0x4672, Data4: [8]byte{0xb8, 0x7e, 0xce, 0xe9, 0xc4, 0x83, 0x25, 0x7f}}
	fieldApp       = windows.GUID{Data1: 0xd78e1e87, Data2: 0x8644, Data3: 0x4ea5, Data4: [8]byte{0x94, 0x37, 0xd8, 0x09, 0xec, 0xef, 0xc9, 0x71}}
	fieldFlags     = windows.GUID{Data1: 0x632ce23b, Data2: 0x5167, Data3: 0x435c, Data4: [8]byte{0x86, 0xd7, 0xe9, 0x03, 0x68, 0x4a, 0xa8, 0x0c}}
	fieldAdapter   = windows.GUID{Data1: 0x4cd62a49, Data2: 0x59c3, Data3: 0x4969, Data4: [8]byte{0xb7, 0xf3, 0xbd, 0xa5, 0xd3, 0x28, 0x90, 0xa4}}
	fieldProtocol  = windows.GUID{Data1: 0x3971ef2b, Data2: 0x623e, Data3: 0x4f9a, Data4: [8]byte{0x8c, 0xb1, 0x6e, 0x79, 0xb8, 0x06, 0xb9, 0xa7}}
	fieldLocalPort = windows.GUID{Data1: 0x0c1ba1af, Data2: 0x5765, Data3: 0x453f, Data4: [8]byte{0xaf, 0x22, 0xa8, 0xf7, 0x91, 0xac, 0x77, 0x5b}}
	fieldPort      = windows.GUID{Data1: 0xc35a604d, Data2: 0xd22b, Data3: 0x4e1a, Data4: [8]byte{0x91, 0xb4, 0x68, 0xf6, 0x74, 0xee, 0x67, 0x4b}}
	fieldRemote    = windows.GUID{Data1: 0xb235ae9a, Data2: 0x1d64, Data3: 0x49b8, Data4: [8]byte{0xa4, 0x4c, 0x5f, 0xf3, 0xd9, 0x09, 0x50, 0x45}}
)

var shield struct {
	sync.Mutex
	engine  uintptr // 0 是没开
	luid    uint64  // 虚拟网卡。规则里要放它的地址，所以放在这里，不会被搬动
	sub     windows.GUID
	device  string
	key     string // 哪张网卡、哪些网段
	checked time.Time
}

// 参数里的地址在调用完之前不能变。少了下面这行，栈变大时系统会写到旧地方去。
//
//go:uintptrescapes
func fwpCall(p *windows.LazyProc, args ...uintptr) error {
	if err := p.Find(); err != nil {
		return err
	}
	if code, _, _ := p.Call(args...); code != 0 {
		return fmt.Errorf("%s: %w", p.Name, windows.Errno(code))
	}
	return nil
}

func raiseShield(device string) error {
	shield.Lock()
	defer shield.Unlock()
	fail := func(err error) error {
		return fmt.Errorf("%s%w", t("防火墙规则没有加上，有的程序会绕过 Flow：", "Could not add the firewall rules, so some apps could bypass Flow: "), err)
	}
	card, err := net.InterfaceByName(device)
	if err != nil {
		return fail(err)
	}
	if err = fwpCall(indexToLuid, uintptr(card.Index), uintptr(unsafe.Pointer(&shield.luid))); err != nil {
		return fail(err)
	}
	near := nearby()
	key := fmt.Sprint(shield.luid, near)
	if shield.engine != 0 && shield.key == key && shieldUp() {
		return nil
	}
	rules := winRules(near)
	engine, sub, err := loadShield(rules)
	if err != nil {
		return fail(err)
	}
	// 新的加好了才撤旧的，中间没有空档。
	old := shield.engine
	shield.engine, shield.sub, shield.device, shield.key, shield.checked = engine, sub, device, key, time.Now()
	if old != 0 {
		_ = fwpCall(fwpClose, old)
	}
	cutOld(card, rules)
	return nil
}

// loadShield 拿着锁调用。
func loadShield(rules []winRule) (engine uintptr, sub windows.GUID, err error) {
	name, _ := windows.UTF16PtrFromString(shieldDisplay)
	display := fwpDisplay{name: name}
	session := &fwpSession{display: display, flags: fwpDynamic}
	if err = fwpCall(fwpOpen, 0, 0xFFFFFFFF, 0, uintptr(unsafe.Pointer(session)), uintptr(unsafe.Pointer(&engine))); err != nil {
		return 0, sub, err
	}
	defer func() {
		if err != nil {
			_ = fwpCall(fwpClose, engine) // 关掉就全撤了
			engine = 0
		}
	}()
	if sub, err = windows.GenerateGUID(); err != nil {
		return
	}
	if err = fwpCall(fwpAddLayer, engine, uintptr(unsafe.Pointer(&fwpSubLayer{key: sub, display: display, weight: 0xFFFE})), 0); err != nil {
		return
	}
	path, err := os.Executable()
	if err != nil {
		return
	}
	file, err := windows.UTF16PtrFromString(path)
	if err != nil {
		return
	}
	var app *fwpBlob
	if err = fwpCall(fwpAppID, uintptr(unsafe.Pointer(file)), uintptr(unsafe.Pointer(&app))); err != nil {
		return
	}
	defer func() { _, _, _ = fwpFree.Call(uintptr(unsafe.Pointer(&app))) }()

	add := func(weight int, allow bool, layer windows.GUID, conditions ...fwpCondition) error {
		f := &fwpFilter{display: display, layer: layer, sub: sub, weight: fwpValue{fwpUint8, uintptr(weight)}, action: fwpAction{kind: fwpBlock}}
		if allow {
			f.action.kind = fwpPermit
		}
		if len(conditions) > 0 {
			f.count, f.conditions = uint32(len(conditions)), &conditions[0]
		}
		var id uint64
		return fwpCall(fwpAddFilter, engine, uintptr(unsafe.Pointer(f)), 0, uintptr(unsafe.Pointer(&id)))
	}
	number := func(field windows.GUID, kind uint32, value uintptr) fwpCondition {
		return fwpCondition{field: field, value: fwpValue{kind, value}}
	}
	out, both := []windows.GUID{layerOut4, layerOut6}, []windows.GUID{layerOut4, layerOut6, layerIn4, layerIn6}
	// 权重大的先看。最后才加「全部拦住」。
	for i, r := range rules {
		weight := len(rules) - i
		layers, conditions := both, []fwpCondition{}
		switch r.what {
		case winSelf:
			conditions = append(conditions, number(fieldApp, fwpBlobType, uintptr(unsafe.Pointer(app))))
		case winLoopback:
			conditions = append(conditions, fwpCondition{field: fieldFlags, match: fwpAnySet, value: fwpValue{fwpUint32, fwpIsLoopback}})
		case winTun:
			conditions = append(conditions, number(fieldAdapter, fwpUint64, uintptr(unsafe.Pointer(&shield.luid))))
		case winDHCP:
			layers = []windows.GUID{layerOut4, layerIn4}
			conditions = append(conditions, number(fieldProtocol, fwpUint8, windows.IPPROTO_UDP), number(fieldLocalPort, fwpUint16, 68), number(fieldPort, fwpUint16, 67))
		case winDNS:
			layers = out
			conditions = append(conditions, number(fieldPort, fwpUint16, 53), number(fieldPort, fwpUint16, 853)) // 同一项写两个，对上一个就算
		case winLan:
			four, six, keep := lanConditions(r.nets)
			for _, layer := range both {
				list := four
				if layer == layerOut6 || layer == layerIn6 {
					list = six
				}
				if err = add(weight, r.allow, layer, list...); err != nil {
					return
				}
			}
			runtime.KeepAlive(keep)
			continue
		}
		for _, layer := range layers {
			if err = add(weight, r.allow, layer, conditions...); err != nil {
				return
			}
		}
	}
	return
}

// lanConditions 规则里只放得下地址，所以把指着的东西一起交出去，用完之前不能被回收。
func lanConditions(nets []netip.Prefix) (four, six []fwpCondition, keep []any) {
	for _, n := range nets {
		if n.Addr().Is4() {
			a := n.Addr().As4()
			v := &fwpNet4{address: binary.BigEndian.Uint32(a[:]), mask: ^uint32(0) << (32 - n.Bits())}
			four, keep = append(four, fwpCondition{field: fieldRemote, value: fwpValue{fwpMask4, uintptr(unsafe.Pointer(v))}}), append(keep, v)
		} else {
			v := &fwpNet6{address: n.Addr().As16(), bits: uint8(n.Bits())}
			six, keep = append(six, fwpCondition{field: fieldRemote, value: fwpValue{fwpMask6, uintptr(unsafe.Pointer(v))}}), append(keep, v)
		}
	}
	return
}

// shieldUp 系统的筛选服务重启过的话，规则就没了。拿着锁调用。
func shieldUp() bool {
	var layer *fwpSubLayer
	if err := fwpCall(fwpGetLayer, shield.engine, uintptr(unsafe.Pointer(&shield.sub)), uintptr(unsafe.Pointer(&layer))); err != nil {
		return false
	}
	_, _, _ = fwpFree.Call(uintptr(unsafe.Pointer(&layer)))
	return true
}

// tendShield 换了网络就更新放行的网段；隔一阵看看规则还在不在。
func tendShield() error {
	shield.Lock()
	device, key := shield.device, shield.key
	idle := shield.engine == 0
	fresh := time.Since(shield.checked) < 20*time.Second
	if !idle && !fresh {
		shield.checked = time.Now()
	}
	shield.Unlock()
	if idle || fresh && strings.HasSuffix(key, fmt.Sprint(nearby())) {
		return nil
	}
	if _, err := net.InterfaceByName(device); err != nil {
		return nil // 虚拟网卡不见了，由 tunGone 处理，规则先留着挡住
	}
	return raiseShield(device)
}

func dropShield() {
	shield.Lock()
	defer shield.Unlock()
	if shield.engine == 0 {
		return
	}
	if err := fwpCall(fwpClose, shield.engine); err != nil {
		logLine("shield " + err.Error())
	}
	shield.engine, shield.device, shield.key = 0, "", ""
}

// ---------- 断开旧连接 ----------

type tcpRow struct {
	state, localAddr, localPort, remoteAddr, remotePort, process uint32
}

// cutOld 规则会挡住旧连接的数据，可是程序要等很久才知道断了。直接断开，让它马上重连，重连就走虚拟网卡了。
// IPv6 的断不了，只能等它自己超时。
func cutOld(card *net.Interface, rules []winRule) {
	ours := []netip.Addr{}
	addresses, _ := card.Addrs()
	for _, a := range addresses {
		if n, err := netip.ParsePrefix(a.String()); err == nil {
			ours = append(ours, n.Addr().Unmap())
		}
	}
	rows, err := tcpRows()
	if err != nil {
		logLine("shield " + err.Error())
		return
	}
	me := uint32(os.Getpid())
	for _, r := range rows {
		const listening, deleting = 2, 12
		if r.process == me || r.state == listening || r.state == deleting || !bypassing(rowAddr(r.localAddr), rowAddr(r.remoteAddr), ours, rules) {
			continue
		}
		r.state = deleting
		_, _, _ = setTCPEntry.Call(uintptr(unsafe.Pointer(&r)))
	}
}

func rowAddr(n uint32) netip.Addr {
	return netip.AddrFrom4([4]byte{byte(n), byte(n >> 8), byte(n >> 16), byte(n >> 24)})
}

func tcpRows() ([]tcpRow, error) {
	const allWithProcess = 5
	size := uint32(1 << 16)
	for range 6 {
		buf := make([]uint32, size/4+1)
		size = uint32(len(buf) * 4)
		code, _, _ := getTCPTable.Call(uintptr(unsafe.Pointer(&buf[0])), uintptr(unsafe.Pointer(&size)), 0, windows.AF_INET, allWithProcess, 0)
		switch windows.Errno(code) {
		case 0:
			n := min(int(buf[0]), (len(buf)-1)*4/int(unsafe.Sizeof(tcpRow{})))
			if n == 0 {
				return nil, nil
			}
			return slices.Clone(unsafe.Slice((*tcpRow)(unsafe.Pointer(&buf[1])), n)), nil
		case windows.ERROR_INSUFFICIENT_BUFFER:
			size += 1 << 14
		default:
			return nil, fmt.Errorf("GetExtendedTcpTable: %w", windows.Errno(code))
		}
	}
	return nil, errors.New("GetExtendedTcpTable: table keeps growing")
}
