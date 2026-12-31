package main

import (
	"io"
	"net"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"golang.org/x/sys/windows"
)

// TestShieldIdle 没开过时，停止和收拾都不碰系统。
func TestShieldIdle(t *testing.T) {
	dropShield()
	if err := tendShield(); err != nil {
		t.Fatal(err)
	}
}

// TestShieldReal 真的加上规则，看该拦的拦不拦、该放的放不放、撤了还不还原。
// 要管理员权限，约 20 秒，期间这台电脑的其他程序上不了网。不用打开 Flow，拿回环网卡当虚拟网卡。
func TestShieldReal(t *testing.T) {
	if os.Getenv("FLOW_SHIELD_AS") == "other" {
		t.Logf("结果 tcp=%v dns=%v", canTCP(nil), canDNS("223.5.5.5"))
		return
	}
	if os.Getenv("FLOW_SHIELD_REAL") == "" || !windows.GetCurrentProcessToken().IsElevated() {
		t.Skip("要用管理员身份运行，并设 FLOW_SHIELD_REAL=1")
	}
	if other := otherTun(); other != "" {
		t.Fatal("有别的虚拟网卡开着，先停掉：" + other)
	}
	device := ""
	for _, i := range adapters() {
		if i.Flags&net.FlagLoopback != 0 {
			device = i.Name
		}
	}
	if all, _ := net.Interfaces(); device == "" {
		for _, i := range all {
			if i.Flags&net.FlagLoopback != 0 {
				device = i.Name
			}
		}
	}

	// 规则按程序的路径认 Flow 自己，所以「别的程序」要换个文件。
	self, err := os.Executable()
	if err != nil {
		t.Fatal(err)
	}
	data, err := os.ReadFile(self)
	if err != nil {
		t.Fatal(err)
	}
	other := filepath.Join(t.TempDir(), "other.exe")
	if err = os.WriteFile(other, data, 0o755); err != nil {
		t.Fatal(err)
	}
	ask := func() string {
		c := exec.Command(other, "-test.run", "^TestShieldReal$", "-test.v")
		c.Env = append(os.Environ(), "FLOW_SHIELD_AS=other")
		out, _ := c.CombinedOutput()
		_, rest, _ := strings.Cut(string(out), "结果 ")
		line, _, _ := strings.Cut(rest, "\n")
		return strings.TrimSpace(line)
	}
	check := func(ok bool, what string) {
		if ok {
			t.Log("正常  " + what)
		} else {
			t.Error("不对  " + what)
		}
	}
	const open, shut = "tcp=true dns=true", "tcp=false dns=false"
	if got := ask(); got != open {
		t.Fatal("没加规则时就连不上测试地址，测不了：" + got)
	}

	// 别的程序在加规则之前就连着的连接。用系统自带的 curl 慢慢下载。
	old := exec.Command("curl.exe", "-s", "-o", "NUL", "--limit-rate", "2k", "-m", "60", "http://speed.cloudflare.com/__down?bytes=9000000")
	old.Stdout, old.Stderr = io.Discard, io.Discard
	ended := make(chan struct{})
	started := old.Start() == nil
	if started {
		go func() { _ = old.Wait(); close(ended) }()
		defer func() { _ = old.Process.Kill() }()
		time.Sleep(4 * time.Second)
		select {
		case <-ended:
			started = false
		default:
		}
	}

	defer dropShield()
	if err = raiseShield(device); err != nil {
		t.Fatal(err)
	}
	if started {
		select {
		case <-ended:
			check(true, "之前就连着的连接被断开")
		case <-time.After(8 * time.Second):
			check(false, "之前就连着的连接被断开")
		}
	} else {
		t.Log("没测  旧连接没有建立起来")
	}
	got := ask()
	check(got == shut, "别的程序被拦住："+got)
	check(canTCP(nil), "Flow 自己能连")
	check(canDNS("223.5.5.5"), "Flow 自己能查域名")
	first := shield.engine
	check(raiseShield(device) == nil && shield.engine == first, "没有变化时不重新加")
	shield.key = "换过网络"
	check(raiseShield(device) == nil && shield.engine != first, "换了网络会重新加")
	got = ask()
	check(got == shut, "重新加以后还拦着："+got)
	dropShield()
	got = ask()
	check(got == open, "撤掉以后恢复："+got)
}
