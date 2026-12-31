package main

import (
	"net"
	"net/netip"
	"slices"
)

// 防止绕过虚拟网卡。虚拟网卡只改了路由，两种连接照样从真实网卡直接出去：
// 打开 Flow 之前就连着的，和指定了走哪张网卡的。所以虚拟网卡开着时，再用系统的防火墙拦住它们。
// Mac 用 pf，见 shield_darwin.go；Windows 用 WFP，见 shield_windows.go。安卓的系统自己会处理。

// localNets 和 chain.go 的 rules 里直连的那些一样，再加上广播。
var localNets = []string{"10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "169.254.0.0/16", "224.0.0.0/4", "255.255.255.255/32", "fc00::/7", "fe80::/10", "ff00::/8"}

// nearby 真实网卡直接连着的网段。公司内网可能用公网那样的地址，只按私有网段放行会连不上。
func nearby() []string {
	list := []string{}
	for _, i := range adapters() {
		if skipAdapter(i.Name) || i.Flags&net.FlagPointToPoint != 0 {
			continue
		}
		addresses, _ := i.Addrs()
		for _, a := range addresses {
			if _, n, err := net.ParseCIDR(a.String()); err == nil && !n.IP.IsLinkLocalUnicast() {
				if ones, _ := n.Mask.Size(); ones >= 8 {
					list = append(list, n.String())
				}
			}
		}
	}
	slices.Sort(list)
	return slices.Compact(list)
}

// ---------- Windows 的规则 ----------

// winRule 从上到下第一条对得上的算数。
type winRule struct {
	what  string
	allow bool
	nets  []netip.Prefix // 只有 lan 用
}

const (
	winSelf     = "Flow"
	winLoopback = "loopback"
	winTun      = "virtual adapter"
	winDHCP     = "DHCP"
	winDNS      = "DNS"
	winLan      = "local network"
	winAll      = "everything else"
)

func winRules(nearby []string) []winRule {
	nets := []netip.Prefix{}
	for _, text := range append(slices.Clone(localNets), nearby...) {
		if n, err := netip.ParsePrefix(text); err == nil && !slices.Contains(nets, n.Masked()) {
			nets = append(nets, n.Masked())
		}
	}
	return []winRule{
		{what: winSelf, allow: true},
		{what: winLoopback, allow: true},
		{what: winTun, allow: true},
		{what: winDHCP, allow: true},
		{what: winDNS}, // 局域网里的路由器也能查域名，从那里查就漏了
		{what: winLan, allow: true, nets: nets},
		{what: winAll},
	}
}

// bypassing 这条已经连着的连接是不是绕过了虚拟网卡，要不要断开。ours 是虚拟网卡的地址。
func bypassing(local, remote netip.Addr, ours []netip.Addr, rules []winRule) bool {
	if local.IsLoopback() || remote.IsLoopback() || remote.IsUnspecified() || slices.Contains(ours, local) {
		return false
	}
	for _, r := range rules {
		for _, n := range r.nets {
			if n.Contains(remote) {
				return false
			}
		}
	}
	return true
}
