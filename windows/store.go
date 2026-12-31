package main

import (
	"bytes"
	"encoding/json"
	"errors"
	"os"
	"path/filepath"
	"sync"
)

// 设置存在用户自己的目录里：%LOCALAPPDATA%\Flow\settings.json。

type profile struct {
	ID     string `json:"id"`
	Name   string `json:"name"`
	URL    string `json:"url"`
	At     int64  `json:"at"`
	Count  int    `json:"count"`
	Used   int64  `json:"used"`
	Total  int64  `json:"total"`
	Expire int64  `json:"expire"`
}

type settings struct {
	Lang        string          `json:"lang"`
	Theme       string          `json:"theme"`
	Style       string          `json:"style"`
	Tun         bool            `json:"tun"`
	Exit        json.RawMessage `json:"exit,omitempty"`
	Node        string          `json:"node"`
	Profile     string          `json:"profile"`
	Profiles    []profile       `json:"profiles"`
	AutoUpdate  bool            `json:"autoUpdate"`
	UpdateLater string          `json:"updateLater"`
	IPAuto      bool            `json:"ipAuto"`
	// Stay 关窗口时收到托盘继续运行；Hinted 是已经提示过一次收到哪里去了。
	Stay   bool `json:"stay"`
	Hinted bool `json:"hinted"`
}

var (
	home  string
	prefs = settings{Style: "{}", Tun: true, AutoUpdate: true, IPAuto: true, Stay: true}
	// prefsMu 只保护 prefs，拿着它时不要去做慢的事。
	prefsMu sync.Mutex
)

// saved 是上次存好的内容，下次保存前先写进备份。
var saved []byte

func openStore(dir string) error {
	home = dir
	if err := os.MkdirAll(filepath.Join(home, "core"), 0o700); err != nil {
		return err
	}
	path := filepath.Join(home, "settings.json")
	data, err := os.ReadFile(path)
	missing := errors.Is(err, os.ErrNotExist)
	if err != nil && !missing {
		return err
	}
	if !missing && readSettings(data) {
		return nil
	}
	backup, backupErr := os.ReadFile(path + ".bak")
	if missing && errors.Is(backupErr, os.ErrNotExist) {
		return nil // 第一次打开
	}
	if !missing {
		// 坏文件留着，以后还能翻出来看。
		_ = os.Rename(path, path+".bad")
	}
	if backupErr == nil && readSettings(backup) {
		say(t("设置文件损坏了，已经换回上一次的备份。请核对一下静态 IP 和配置", "The settings file was damaged. The last backup was restored. Please check your static IP and profiles"))
		return writeFile(path, backup)
	}
	// 不知道以前填没填静态 IP，不能当成没填：标成读不出来，等用户重新填或者清空。
	prefs.Exit = json.RawMessage(`"damaged"`)
	say(t("设置文件和备份都损坏了，已经恢复成默认设置。请重新填写静态 IP 和配置", "The settings file and its backup were damaged. Defaults were restored. Please enter your static IP and profiles again"))
	return nil
}

// readSettings 读得出来才换上。空文件、全是 0、半截内容都不算。
func readSettings(data []byte) bool {
	fresh := prefs
	if !bytes.HasPrefix(bytes.TrimSpace(data), []byte("{")) || json.Unmarshal(data, &fresh) != nil {
		return false
	}
	prefs, saved = fresh, data
	return true
}

func get() settings {
	prefsMu.Lock()
	defer prefsMu.Unlock()
	s := prefs
	s.Profiles = append([]profile{}, prefs.Profiles...)
	return s
}

func edit(change func(*settings)) {
	prefsMu.Lock()
	change(&prefs)
	data, err := json.MarshalIndent(prefs, "", "  ")
	path := filepath.Join(home, "settings.json")
	if err == nil && saved != nil {
		err = writeFile(path+".bak", saved)
	}
	if err == nil {
		err = writeFile(path, data)
	}
	if err == nil {
		saved = data
	}
	prefsMu.Unlock()
	if err != nil {
		say(t("设置没有存上：", "Could not save settings: ") + err.Error())
	}
}

// writeFile 先写到旁边，真正落到磁盘上再换过去，断电也不会留下半个文件。
func writeFile(path string, data []byte) error {
	temp := path + ".tmp"
	file, err := os.OpenFile(temp, os.O_CREATE|os.O_TRUNC|os.O_WRONLY, 0o600)
	if err != nil {
		return err
	}
	_, err = file.Write(data)
	if err = errors.Join(err, file.Sync(), file.Close()); err != nil {
		_ = os.Remove(temp)
		return err
	}
	return os.Rename(temp, path)
}

// exitNode 是用户填的静态 IP；nil 是没填。
// 读不出来时一定要报错，不能当成没填：那样会悄悄改用机场的 IP。
func exitNode() (node, error) {
	raw := get().Exit
	if len(raw) == 0 || string(raw) == "null" {
		return nil, nil
	}
	var n node
	if err := decode(raw, &n); err != nil || str(n, "type") == "" {
		return nil, errors.New(t("静态 IP 的设置读不出来，请重新填一次", "Cannot read static IP settings. Please enter them again"))
	}
	return n, nil
}

func setExit(n node) {
	raw, _ := json.Marshal(n)
	if n == nil {
		raw = nil
	}
	edit(func(s *settings) { s.Exit = raw })
}

func currentProfile() *profile {
	s := get()
	for i := range s.Profiles {
		if s.Profiles[i].ID == s.Profile {
			return &s.Profiles[i]
		}
	}
	if len(s.Profiles) > 0 {
		return &s.Profiles[0]
	}
	return nil
}

func findProfile(id string) *profile {
	for _, p := range get().Profiles {
		if p.ID == id {
			return &p
		}
	}
	return nil
}

func nodesFile(id string) string { return filepath.Join(home, "nodes-"+id+".json") }

func loadNodes(id string) []node {
	var nodes []node
	if data, err := os.ReadFile(nodesFile(id)); err == nil {
		_ = decode(data, &nodes)
	}
	// 以前存下的文件里可能有现在不要的节点。
	return cleanNodes(nodes)
}

func currentNodes() []node {
	if p := currentProfile(); p != nil {
		return loadNodes(p.ID)
	}
	return nil
}

// saveProfile 已有的替换，没有的加在最后。第一份自动选中。
func saveProfile(p profile, nodes []node) error {
	if nodes != nil {
		data, err := json.Marshal(nodes)
		if err != nil {
			return err
		}
		if err = writeFile(nodesFile(p.ID), data); err != nil {
			return err
		}
	}
	edit(func(s *settings) {
		for i := range s.Profiles {
			if s.Profiles[i].ID == p.ID {
				s.Profiles[i] = p
				return
			}
		}
		s.Profiles = append(s.Profiles, p)
		if len(s.Profiles) == 1 {
			s.Profile = p.ID
		}
	})
	return nil
}

func removeProfile(id string) {
	edit(func(s *settings) {
		left := []profile{}
		for _, p := range s.Profiles {
			if p.ID != id {
				left = append(left, p)
			}
		}
		s.Profiles = left
		if s.Profile == id {
			s.Profile = ""
			if len(left) > 0 {
				s.Profile = left[0].ID
			}
		}
	})
	_ = os.Remove(nodesFile(id))
}
