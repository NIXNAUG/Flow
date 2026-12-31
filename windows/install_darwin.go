package main

import (
	"errors"
	"os"
	"os/exec"
	"strings"
)

// 安装和卸载后台进程。用系统自己的密码框，Flow 看不到密码。

const (
	helperDir = "/Library/PrivilegedHelperTools"
	plistDir  = "/Library/LaunchDaemons"
)

const plist = `<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
	<key>Label</key><string>` + coreLabel + `</string>
	<key>ProgramArguments</key><array><string>` + helperDir + `/` + coreLabel + `</string><string>--core</string></array>
	<key>RunAtLoad</key><true/>
	<key>KeepAlive</key><true/>
	<key>ThrottleInterval</key><integer>1</integer>
	<key>ExitTimeOut</key><integer>15</integer>
	<key>ProcessType</key><string>Interactive</string>
</dict>
</plist>
`

// 先复制到只有 root 能写的地方，再核对内容，对上了才换过去：核对之后没人能再改它。
const installScript = `set -eu
export PATH=/usr/bin:/bin:/usr/sbin:/sbin
umask 022
src=$1; sum=$2; plist=$3; label=` + coreLabel + `; bin=` + helperDir + `/$label; conf=` + plistDir + `/$label.plist
[ -d ` + helperDir + ` ] || { mkdir ` + helperDir + `; chown root:wheel ` + helperDir + `; chmod 1755 ` + helperDir + `; }
rm -f "$bin.new" "$conf.new"
cp -X "$src" "$bin.new"
chown root:wheel "$bin.new"; chmod 755 "$bin.new"
[ "$(shasum -a 256 "$bin.new" | cut -c1-64)" = "$sum" ] || { rm -f "$bin.new"; echo "file changed" >&2; exit 1; }
printf '%s' "$plist" > "$conf.new"
chown root:wheel "$conf.new"; chmod 644 "$conf.new"
launchctl bootout "system/$label" 2>/dev/null || true
n=0; while launchctl print "system/$label" >/dev/null 2>&1 && [ $n -lt 80 ]; do sleep 0.25; n=$((n+1)); done
mv -f "$bin.new" "$bin"; mv -f "$conf.new" "$conf"
launchctl enable "system/$label"
n=0; until launchctl bootstrap system "$conf"; do n=$((n+1)); [ $n -lt 10 ] || exit 1; sleep 0.5; done
`

// 设置和订阅留着，重装后还能用。
const removeScript = `export PATH=/usr/bin:/bin:/usr/sbin:/sbin
label=` + coreLabel + `
launchctl bootout "system/$label" 2>/dev/null
n=0; while launchctl print "system/$label" >/dev/null 2>&1 && [ $n -lt 80 ]; do sleep 0.25; n=$((n+1)); done
pfctl -a ` + shieldAnchor + ` -F rules 2>/dev/null
rm -f "` + helperDir + `/$label" "` + helperDir + `/$label.new" "` + plistDir + `/$label.plist" "` + plistDir + `/$label.plist.new" /var/run/io.github.nixnaug.flow.sock
[ ! -e "` + helperDir + `/$label" ] && [ ! -e "` + plistDir + `/$label.plist" ]
`

var errDenied = errors.New("cancelled")

// asRoot 弹系统的密码框，以 root 运行一段固定的脚本。参数由 AppleScript 负责加引号。
func asRoot(prompt, script string, args ...string) error {
	const apple = `on run argv
	set cmd to "/bin/sh -c " & quoted form of (item 2 of argv) & " sh"
	repeat with i from 3 to count of argv
		set cmd to cmd & " " & quoted form of (item i of argv)
	end repeat
	do shell script cmd with prompt (item 1 of argv) with administrator privileges
end run`
	out, err := exec.Command("/usr/bin/osascript", append([]string{"-e", apple, prompt, script}, args...)...).CombinedOutput()
	if err == nil {
		return nil
	}
	if strings.Contains(string(out), "-128") {
		return errDenied
	}
	return errors.New(strings.TrimSpace(string(out)))
}

func installCore() error {
	path, err := os.Executable()
	if err != nil {
		return err
	}
	return asRoot(t("Flow 要安装后台程序，用来建立虚拟网卡。只有第一次打开和更新后需要。",
		"Flow needs to install its background service to create the virtual adapter. This is only needed once and after updates."),
		installScript, path, selfHash(), plist)
}

func removeCore() error {
	return asRoot(t("Flow 要卸载后台程序。", "Flow needs to remove its background service."), removeScript)
}

func coreInstalled() bool { return exists(plistDir + "/" + coreLabel + ".plist") }
