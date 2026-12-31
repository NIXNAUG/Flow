package main

import (
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"io"
	"net/http"
	"os"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
	"sync"
	"time"
)

// 查 GitHub 上有没有新版本。只问不装：用户点了更新才下载，核对校验值后打开安装程序。

const repo = "NIXNAUG/Flow"

type updates struct {
	mu                          sync.Mutex
	latest, notes, link, digest string
	progress                    int
}

var update = &updates{progress: -1}

func (u *updates) put(out node) {
	u.mu.Lock()
	defer u.mu.Unlock()
	out["newVer"], out["newNotes"], out["loading"] = u.latest, u.notes, u.progress
}

// getAny 代理开着就先走代理，不行再直连。
func getAny(link string, timeout time.Duration) (*http.Response, error) {
	var last error
	for _, viaProxy := range []bool{true, false} {
		if viaProxy && !engine.isRunning() {
			continue
		}
		request, err := http.NewRequest("GET", link, nil)
		if err != nil {
			return nil, err
		}
		request.Header.Set("User-Agent", "Flow/"+version)
		response, err := client(viaProxy, timeout).Do(request)
		if err == nil && response.StatusCode == 200 {
			return response, nil
		}
		if err == nil {
			_ = response.Body.Close()
			err = errors.New(t("服务器返回 ", "Server returned ") + strconv.Itoa(response.StatusCode))
		}
		last = err
	}
	return nil, last
}

func checkUpdate() (bool, error) {
	response, err := getAny("https://api.github.com/repos/"+repo+"/releases/latest", 30*time.Second)
	if err != nil {
		return false, err
	}
	defer response.Body.Close()
	var release struct {
		Tag    string `json:"tag_name"`
		Body   string `json:"body"`
		Assets []struct {
			Name   string `json:"name"`
			Link   string `json:"browser_download_url"`
			Digest string `json:"digest"`
		} `json:"assets"`
	}
	if err := json.NewDecoder(response.Body).Decode(&release); err != nil {
		return false, err
	}
	found := strings.TrimLeft(release.Tag, "vV")
	update.mu.Lock()
	defer update.mu.Unlock()
	update.latest = ""
	for _, a := range release.Assets {
		if strings.HasSuffix(a.Name, installerExt) && newer(found, version) {
			update.latest, update.notes, update.link, update.digest = found, strings.TrimSpace(release.Body), a.Link, strings.TrimPrefix(a.Digest, "sha256:")
			return true, nil
		}
	}
	return false, nil
}

var digits = regexp.MustCompile(`[0-9]+`)

// newer 26.10 比 26.9 新，不能按文字比。
func newer(a, b string) bool {
	x, y := digits.FindAllString(a, -1), digits.FindAllString(b, -1)
	for i := 0; i < len(x) || i < len(y); i++ {
		p, q := 0, 0
		if i < len(x) {
			p, _ = strconv.Atoi(x[i])
		}
		if i < len(y) {
			q, _ = strconv.Atoi(y[i])
		}
		if p != q {
			return p > q
		}
	}
	return false
}

func installUpdate() error {
	update.mu.Lock()
	link, digest, busy := update.link, update.digest, update.progress >= 0
	if link != "" && !busy {
		update.progress = 0
	}
	update.mu.Unlock()
	if link == "" || busy {
		return nil
	}
	step := func(n int) { update.mu.Lock(); update.progress = n; update.mu.Unlock() }
	defer step(-1)
	if len(digest) != 64 {
		// 没有校验值就没法确认下载的是不是原来那份。
		return errors.New(t("这个版本没有校验值，请到 GitHub 手动下载", "This release has no checksum. Download it from GitHub instead"))
	}
	response, err := getAny(link, 30*time.Minute)
	if err != nil {
		return err
	}
	defer response.Body.Close()
	path := filepath.Join(updateDir(), installerName)
	file, err := os.OpenFile(path, os.O_CREATE|os.O_TRUNC|os.O_WRONLY, 0o700)
	if err != nil {
		return err
	}
	sum := sha256.New()
	buffer := make([]byte, 1<<16)
	for size := int64(0); ; {
		n, readErr := response.Body.Read(buffer)
		sum.Write(buffer[:n])
		if _, err = file.Write(buffer[:n]); err != nil {
			break
		}
		if size += int64(n); response.ContentLength > 0 {
			step(int(size * 100 / response.ContentLength))
		}
		if readErr != nil {
			if !errors.Is(readErr, io.EOF) {
				err = readErr
			}
			break
		}
	}
	if closeErr := file.Close(); err == nil {
		err = closeErr
	}
	if err != nil {
		return err
	}
	if !strings.EqualFold(hex.EncodeToString(sum.Sum(nil)), digest) {
		_ = os.Remove(path)
		return errors.New(t("安装包没下载完整，请再试一次", "Incomplete download. Please try again"))
	}
	return runInstaller(path)
}
