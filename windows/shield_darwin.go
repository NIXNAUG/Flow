package main

import (
	"encoding/json"
	"errors"
	"fmt"
	"net"
	"os"
	"os/exec"
	"path/filepath"
	"slices"
	"strings"
	"sync"
	"syscall"
	"time"
)

// 虚拟网卡只改了路由。两种连接照样从真实网卡直接出去：打开 Flow 之前就连着的，和指定了走哪张网卡的。
// 所以虚拟网卡开着时，再用系统自带的防火墙（pf）拦住它们。规则见 mac.go 的 shieldRules。
//
// 规则放在系统留给各个程序的位置（com.apple/ 下面），不动别人的规则，也不改 /etc/pf.conf。
// 它们只在内存里，重启电脑就没有了。后台进程意外退出时规则还在，等于一直挡着，直到它重新启动。

const shieldAnchor = "com.apple/io.github.nixnaug.flow"

var shield struct {
	sync.Mutex
	device  string // 空串是没开
	rules   string
	checked time.Time
}

// shieldMemo 开防火墙时系统给的凭据，关的时候要还回去：别的程序也在用的话，防火墙不会真的关掉。
type shieldMemo struct{ Boot, Token string }

func shieldFile() string { return filepath.Join(home, "shield.json") }

// joinGroup 给自己打上记号，防火墙靠它认出 Flow 的连接。只有 root 能换成这个组，别的程序冒充不了。
// 要在建立任何连接之前做。
func joinGroup() error { return syscall.Setegid(shieldGroup) }

func pfctl(input string, args ...string) (string, error) {
	c := exec.Command("/sbin/pfctl", args...)
	c.Stdin = strings.NewReader(input)
	out, err := c.CombinedOutput()
	if err != nil {
		return "", fmt.Errorf("pfctl %s: %w: %s", strings.Join(args, " "), err, strings.TrimSpace(string(out)))
	}
	return string(out), nil
}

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

func raiseShield(device string) error {
	shield.Lock()
	defer shield.Unlock()
	rules := shieldRules(device, nearby())
	if err := loadShield(rules); err != nil {
		return fmt.Errorf("%s%w", t("防火墙没有打开，有的程序会绕过 Flow：", "The firewall did not start, so some apps could bypass Flow: "), err)
	}
	shield.device, shield.rules, shield.checked = device, rules, time.Now()
	return nil
}

func loadShield(rules string) error {
	// 别的程序换掉了系统的主规则的话，放进去也不起作用。
	main, err := pfctl("", "-s", "rules")
	if err != nil {
		return err
	}
	if !strings.Contains(main, `anchor "com.apple/*"`) {
		return errors.New(t("系统防火墙的主规则被别的软件换掉了", "another app replaced the main firewall ruleset"))
	}
	memo, first := readShield()
	if first {
		// 先记下再动手：中途出事，下次启动也知道要收拾。
		if err = writeShield(memo); err != nil {
			return err
		}
	}
	if _, err = pfctl(rules, "-o", "none", "-a", shieldAnchor, "-f", "-"); err != nil {
		return err
	}
	if memo.Token == "" || !pfOn() {
		out, err := pfctl("", "-E")
		if err != nil {
			return err
		}
		if memo.Token = field(out, "Token"); memo.Token == "" {
			return errors.New("no token: " + strings.TrimSpace(out))
		}
		if err = writeShield(memo); err != nil {
			return err
		}
	}
	if first {
		// 防火墙本来就开着时，记住的旧连接不会再查规则。
		if _, err = pfctl("", "-F", "states"); err != nil {
			return err
		}
	}
	if !shieldUp() {
		return errors.New("rules are not active")
	}
	return nil
}

func pfOn() bool {
	out, err := pfctl("", "-s", "info")
	return err == nil && strings.Contains(out, "Status: Enabled")
}

func shieldUp() bool {
	out, err := pfctl("", "-a", shieldAnchor, "-s", "rules")
	return err == nil && strings.Contains(out, "block return out quick all") && pfOn()
}

// tendShield 换了网络就更新放行的网段；隔一阵看看规则还在不在，别的程序可能把防火墙关了。
func tendShield() error {
	shield.Lock()
	device, rules, checked := shield.device, shield.rules, shield.checked
	shield.Unlock()
	if device == "" {
		return nil
	}
	if shieldRules(device, nearby()) == rules {
		if time.Since(checked) < 20*time.Second {
			return nil
		}
		if shieldUp() {
			shield.Lock()
			shield.checked = time.Now()
			shield.Unlock()
			return nil
		}
		logLine("shield is gone, raising again")
	}
	return raiseShield(device)
}

// dropShield 停止后还原。没开过就什么都不做；上次没来得及收拾的也在这里收拾。
func dropShield() {
	shield.Lock()
	defer shield.Unlock()
	memo, none := readShield()
	if none {
		return
	}
	var err error
	for range 3 {
		if _, err = pfctl("", "-a", shieldAnchor, "-F", "rules"); err == nil {
			break
		}
		time.Sleep(200 * time.Millisecond)
	}
	shield.device, shield.rules = "", ""
	if err != nil {
		// 记录留着，下次启动或停止时再试。
		logLine("shield " + err.Error())
		say(t("防火墙没有还原，可能上不了网。重启电脑就好", "Could not restore the firewall, so you may be offline. Restarting the Mac fixes it"))
		return
	}
	if memo.Token != "" {
		if _, err = pfctl("", "-X", memo.Token); err != nil {
			logLine("shield " + err.Error())
		}
	}
	_ = os.Remove(shieldFile())
}

// readShield none 是没有这次开机留下的记录。重启过电脑，规则和凭据都已经作废。
func readShield() (memo shieldMemo, none bool) {
	data, err := os.ReadFile(shieldFile())
	if err == nil && json.Unmarshal(data, &memo) == nil && memo.Boot == bootMark() {
		return memo, false
	}
	return shieldMemo{Boot: bootMark()}, true
}

func writeShield(memo shieldMemo) error {
	data, _ := json.Marshal(memo)
	return writeFile(shieldFile(), data)
}
