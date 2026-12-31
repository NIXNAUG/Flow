// Flow 的 Windows 版。界面和安卓版共用 assets/index.html，代理核心是同一份 mihomo，直接编在程序里。
package main

import (
	"fmt"
	"os"
	"path/filepath"
	"sync"
	"time"
)

const version = "26.4.2"

var (
	logMu   sync.Mutex
	logFile *os.File
)

func logPath() string { return filepath.Join(home, "flow.log") }

// logLine 只记警告和错误，每次启动重新开始，最多 2 MB。
func logLine(text string) {
	logMu.Lock()
	defer logMu.Unlock()
	if logFile == nil {
		return
	}
	if at, err := logFile.Seek(0, 1); err != nil || at > 2<<20 {
		return
	}
	_, _ = fmt.Fprintln(logFile, time.Now().Format("01-02 15:04:05"), text)
}

// boot 打开设置、日志和本机服务，返回界面的地址。
func boot(dir string) (string, error) {
	if err := ready(dir); err != nil {
		return "", err
	}
	if get().AutoUpdate {
		go func() {
			if _, err := checkUpdate(); err != nil {
				logLine("update " + err.Error())
			}
		}()
	}
	return serve()
}

// ready 打开设置和日志，让核心待命。
func ready(dir string) error {
	if err := openStore(dir); err != nil {
		return err
	}
	logFile, _ = os.Create(logPath())
	setHome(filepath.Join(home, "core"))
	watchLog(logLine)
	restoreSystemProxy()
	engine.use(engine.match(currentNodes()))
	go engine.loop()
	return nil
}

// quit 收尾：先关掉虚拟网卡和系统代理，再退出。
func quit() {
	done := make(chan struct{})
	engine.set(func() {
		engine.cancel = true
		if engine.abort != nil {
			engine.abort()
		}
	})
	go func() { engine.close(); close(done) }()
	select {
	case <-done:
	case <-time.After(8 * time.Second):
	}
	os.Exit(0)
}
