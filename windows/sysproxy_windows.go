package main

import (
	"encoding/json"
	"errors"
	"os"
	"path/filepath"
	"strconv"

	"golang.org/x/sys/windows"
	"golang.org/x/sys/windows/registry"
)

// 系统代理。改之前先把原来的记下来，停止时还原；上次没来得及还原的，下次启动时还原。

const internetSettings = `Software\Microsoft\Windows\CurrentVersion\Internet Settings`

type systemProxy struct {
	Enable                   uint64
	Server, Override, Script string
	HasServer, HasOverride   bool
	HasScript                bool
}

var setOption = windows.NewLazySystemDLL("wininet.dll").NewProc("InternetSetOptionW")

func proxyMemo() string { return filepath.Join(home, "sysproxy.json") }

func readSystemProxy(k registry.Key) (p systemProxy) {
	p.Enable, _, _ = k.GetIntegerValue("ProxyEnable")
	text := func(name string) (string, bool) { v, _, err := k.GetStringValue(name); return v, err == nil }
	p.Server, p.HasServer = text("ProxyServer")
	p.Override, p.HasOverride = text("ProxyOverride")
	p.Script, p.HasScript = text("AutoConfigURL")
	return p
}

// takeSystemProxy use 为真时指向 Flow；为假时（虚拟网卡开着）把系统代理关掉，
// 免得浏览器仍然连别的代理软件，绕开这条链路。
func takeSystemProxy(port int, use bool) error {
	k, err := registry.OpenKey(registry.CURRENT_USER, internetSettings, registry.QUERY_VALUE|registry.SET_VALUE)
	if err != nil {
		return err
	}
	defer k.Close()
	now := readSystemProxy(k)
	if !use && now.Enable == 0 && now.Script == "" {
		return nil
	}
	if _, err := os.Stat(proxyMemo()); errors.Is(err, os.ErrNotExist) {
		data, _ := json.Marshal(now)
		if err := writeFile(proxyMemo(), data); err != nil {
			return err
		}
	}
	_ = k.DeleteValue("AutoConfigURL")
	if use {
		err = errors.Join(k.SetStringValue("ProxyServer", "127.0.0.1:"+strconv.Itoa(port)),
			k.SetStringValue("ProxyOverride", "localhost;127.*;10.*;172.16.*;172.17.*;172.18.*;172.19.*;172.20.*;172.21.*;172.22.*;172.23.*;172.24.*;172.25.*;172.26.*;172.27.*;172.28.*;172.29.*;172.30.*;172.31.*;192.168.*;<local>"),
			k.SetDWordValue("ProxyEnable", 1))
	} else {
		err = k.SetDWordValue("ProxyEnable", 0)
	}
	announceProxy()
	return err
}

func restoreSystemProxy() {
	data, err := os.ReadFile(proxyMemo())
	if err != nil {
		return
	}
	defer os.Remove(proxyMemo())
	var p systemProxy
	if json.Unmarshal(data, &p) != nil {
		return
	}
	k, err := registry.OpenKey(registry.CURRENT_USER, internetSettings, registry.SET_VALUE)
	if err != nil {
		return
	}
	defer k.Close()
	put := func(name, value string, had bool) {
		if had {
			_ = k.SetStringValue(name, value)
		} else {
			_ = k.DeleteValue(name)
		}
	}
	put("ProxyServer", p.Server, p.HasServer)
	put("ProxyOverride", p.Override, p.HasOverride)
	put("AutoConfigURL", p.Script, p.HasScript)
	_ = k.SetDWordValue("ProxyEnable", uint32(p.Enable))
	announceProxy()
}

// announceProxy 通知已经打开的程序设置变了。
func announceProxy() {
	_, _, _ = setOption.Call(0, 39, 0, 0)
	_, _, _ = setOption.Call(0, 37, 0, 0)
}
