package main

import (
	"encoding/base64"
	"errors"
	"fmt"
	"io"
	"mime"
	"net"
	"net/http"
	"net/url"
	"regexp"
	"strconv"
	"strings"
	"time"

	"github.com/metacubex/mihomo/adapter"
	"github.com/metacubex/mihomo/common/convert"
	"github.com/metacubex/mihomo/config"
	"go.yaml.in/yaml/v3"
)

const maxBody = 32 << 20

// decode 用 YAML 解析器读 JSON：整数就是整数，和核心读配置时一样。
func decode(data []byte, to any) error { return yaml.Unmarshal(data, to) }

type fetched struct {
	nodes              []node
	body               []byte
	name               string
	used, total, until int64
}

func isLink(s string) bool {
	return (strings.HasPrefix(s, "http://") || strings.HasPrefix(s, "https://")) && !strings.Contains(s, "\n")
}

// fetchNodes 的 source 是订阅链接，或者直接粘贴的配置、节点链接。
func fetchNodes(source string) (*fetched, error) {
	got := &fetched{body: []byte(source)}
	if isLink(source) {
		var err error
		if got, err = download(source); err != nil {
			return nil, err
		}
	}
	raw, err := parseNodes(got.body, true)
	if err != nil {
		return nil, err
	}
	if got.nodes = cleanNodes(dropInvalid(cleanNodes(raw))); len(got.nodes) == 0 {
		return nil, errors.New(t("订阅里没有可用的节点", "No usable nodes found in subscription"))
	}
	return got, nil
}

// oneNode 解析单个节点，用于静态 IP 和手动添加。text 是一条节点链接，或者核心格式的 JSON。
func oneNode(text string) (node, error) {
	text = strings.TrimSpace(text)
	var found []node
	if strings.HasPrefix(text, "{") {
		var n node
		if decode([]byte(text), &n) == nil {
			found = []node{n}
		}
	} else {
		found, _ = parseNodes([]byte(text), false)
	}
	for _, n := range found {
		// 名字可能是空的，或者像「剩余流量」那样会被当成信息节点，校验时先换掉。
		name := str(n, "name")
		n["name"] = "node"
		if len(dropInvalid([]node{n})) == 1 {
			n["name"] = name
			return n, nil
		}
	}
	return nil, errors.New(t("这个节点填得不对，核心不接受。请检查各项内容", "Invalid node configuration. Please check all fields"))
}

func parseNodes(body []byte, follow bool) ([]node, error) {
	raw, err := config.UnmarshalRawConfig(body)
	if err != nil {
		nodes, notLinks := convert.ConvertsV2Ray(body)
		if notLinks != nil {
			return nil, errors.New(t("内容不是节点配置，请检查订阅链接是否过期", "Not a valid node config. Check if the subscription link has expired"))
		}
		return nodes, nil
	}
	nodes := raw.Proxy
	if follow {
		for _, provider := range raw.ProxyProvider {
			link, _ := provider["url"].(string)
			if !strings.HasPrefix(link, "http") {
				continue
			}
			got, err := download(link)
			if err != nil {
				return nil, err
			}
			more, err := parseNodes(got.body, false)
			if err != nil {
				return nil, err
			}
			nodes = append(nodes, more...)
		}
	}
	return nodes, nil
}

// dropInvalid 一个写错的节点会让核心拒绝整份配置，所以先逐个校验。
func dropInvalid(nodes []node) []node {
	kept := []node{}
	for _, n := range nodes {
		if proxy, err := adapter.ParseProxy(n); err == nil {
			_ = proxy.Close()
			kept = append(kept, n)
		}
	}
	return kept
}

func client(viaProxy bool, timeout time.Duration) *http.Client {
	transport := &http.Transport{Proxy: nil, DialContext: (&net.Dialer{Timeout: 15 * time.Second}).DialContext, TLSHandshakeTimeout: 15 * time.Second, DisableKeepAlives: true}
	if viaProxy {
		at, _ := url.Parse("http://127.0.0.1:" + strconv.Itoa(engine.currentPort()))
		transport.Proxy = http.ProxyURL(at)
	}
	return &http.Client{Transport: transport, Timeout: timeout}
}

// download 先直接下载；连不上且代理已在运行时，再经代理试一次。
func download(link string) (*fetched, error) {
	got, err := fetchURL(link, false)
	if err != nil && engine.isRunning() {
		if again, second := fetchURL(link, true); second == nil {
			return again, nil
		}
	}
	if err != nil {
		var wrapped *url.Error
		if errors.As(err, &wrapped) {
			err = wrapped.Err // 不把整条订阅链接显示出来
		}
		return nil, fmt.Errorf("%s%w", t("订阅下载失败：", "Failed to download subscription: "), err)
	}
	return got, nil
}

func fetchURL(link string, viaProxy bool) (*fetched, error) {
	request, err := http.NewRequest("GET", link, nil)
	if err != nil {
		return nil, err
	}
	// 机场按 UA 决定给哪种格式，这个标识会拿到 Clash 配置。
	request.Header.Set("User-Agent", "clash.meta")
	response, err := client(viaProxy, 45*time.Second).Do(request)
	if err != nil {
		return nil, err
	}
	defer response.Body.Close()
	if response.StatusCode != 200 {
		return nil, errors.New(t("服务器返回 ", "Server returned ") + strconv.Itoa(response.StatusCode))
	}
	body, err := io.ReadAll(io.LimitReader(response.Body, maxBody+1))
	if err != nil {
		return nil, err
	}
	if len(body) > maxBody {
		return nil, errors.New(t("内容过大", "Response too large"))
	}
	got := &fetched{body: body}
	got.describe(response.Header)
	return got, nil
}

var yamlTail = regexp.MustCompile(`(?i)\.ya?ml$`)

// describe 读机场在响应头里给的名字和流量用量。
func (f *fetched) describe(h http.Header) {
	for _, part := range strings.Split(h.Get("subscription-userinfo"), ";") {
		key, text, _ := strings.Cut(strings.TrimSpace(part), "=")
		value, err := strconv.ParseInt(strings.TrimSpace(text), 10, 64)
		if err != nil {
			continue
		}
		switch strings.TrimSpace(key) {
		case "upload", "download":
			f.used += value
		case "total":
			f.total = value
		case "expire":
			f.until = value * 1000
		}
	}
	if title := h.Get("profile-title"); title != "" {
		if coded, ok := strings.CutPrefix(title, "base64:"); ok {
			if plain, err := base64.StdEncoding.DecodeString(strings.TrimSpace(coded)); err == nil {
				title = string(plain)
			}
		}
		f.name = title
	} else if _, params, err := mime.ParseMediaType(h.Get("content-disposition")); err == nil {
		f.name = params["filename"]
	}
	f.name = strings.TrimSpace(yamlTail.ReplaceAllString(f.name, ""))
}

// titleOf 机场没给名字时，用网址的域名；域名是 IP 的看不出是谁，就叫「订阅」。
func titleOf(source string) string {
	if !isLink(source) {
		return t("本地配置", "Local profile")
	}
	if u, err := url.Parse(source); err == nil && u.Hostname() != "" && net.ParseIP(u.Hostname()) == nil {
		return u.Hostname()
	}
	return t("订阅", "Subscription")
}
