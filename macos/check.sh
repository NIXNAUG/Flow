#!/bin/bash
# 检查虚拟网卡有没有漏。分三次运行，结果记在 result.txt：
#   bash check.sh before   还没点启动时
#   bash check.sh on       点启动、连上以后
#   bash check.sh after    点停止以后
#   bash check.sh log      出错时：取出 Flow 的日志，去掉地址和域名
# 不记录 IP 地址和账号，只记结论。
cd "$(dirname "$0")" || exit 1
# 终端里可能设了代理变量，curl 会绕到别的代理软件去。
unset http_proxy https_proxy all_proxy HTTP_PROXY HTTPS_PROXY ALL_PROXY
dir=.check; mkdir -p "$dir"; log=result.txt
say() { echo "$1"; echo "$1" >> "$log"; }
ip4() { for u in https://api.ipify.org https://ipv4.icanhazip.com; do r=$(curl -4 -s -m 12 "$u") && [ -n "$r" ] && echo "$r" && return; done; }
v6() { curl -6 -k -s -o /dev/null -m 8 "https://[2606:4700:4700::1111]/"; }
# 去掉会自己变的列，只留目标、网关、网卡。
routes() { netstat -rn -f "$1" | awk '/^(default|[0-9a-f:.\/]+%?)/ && $3 !~ /^UHL/ {print $1, $2, $4}' | grep -v 'utun[0-9]*$' | sort -u; }
dns() { scutil --dns | sed -n '/^resolver #1$/,/^$/p' | grep nameserver; }
card=$(route -n get default 2>/dev/null | awk '/interface:/ {print $2}')
# 别的 VPN 不改默认路由，只加更细的路由，所以要看去外网实际走哪张网卡。
out=$(route -n get 1.1.1.1 2>/dev/null | awk '/interface:/ {print $2}')

case "$1" in
before)
  : > "$log"
  say "== 启动前  macOS $(sw_vers -productVersion)  $(uname -m)  $(date '+%m-%d %H:%M')"
  case "$card $out" in *utun*) say "不对  现在有别的 VPN 开着（${out}），退出它再重新运行这一步"; exit 1;; esac
  scutil --proxy | grep -Eq '(HTTP|HTTPS|SOCKS)Enable : 1' && say "注意  系统代理开着，多半是别的代理软件没退干净，先退出它再重新运行这一步"
  echo "$card" > $dir/card; ip4 > $dir/ip; dns > $dir/dns; routes inet > $dir/r4; routes inet6 > $dir/r6
  [ -s $dir/ip ] && say "正常  能上网" || say "不对  现在就上不了网，先弄好网络"
  if v6; then say "正常  这个网络有 IPv6，能测 IPv6 漏不漏"; else say "注意  这个网络没有 IPv6，连上以后改看 IPv6 的路由有没有进虚拟网卡"; fi
  ;;
on)
  say "== 连着  $(date '+%m-%d %H:%M')"
  [ -s $dir/ip ] || { echo "先在没点启动时运行：bash check.sh before"; exit 1; }
  # Flow 没在运行时测出来的都是直连，不能当成漏。
  pgrep -x Flow >/dev/null || { say "没测  Flow 没有在运行，先运行 bash run.sh，连上以后再测"; exit 1; }
  case "$out" in utun*) ;; *) say "不对  Flow 在运行，但流量没有进虚拟网卡（走的是 ${out:-无}）。看界面上是不是已经连上、「虚拟网卡」开没开"; exit 1;; esac
  now=$(ip4)
  if [ -z "$now" ]; then say "不对  连上以后打不开网页"; elif [ "$now" = "$(cat $dir/ip)" ]; then say "不对  出口还是原来的 IP，没有走代理"; else say "正常  出口 IP 已经变了，请和界面上显示的核对：$(echo "$now" | sed -E 's/\.[0-9]+\.[0-9]+$/.x.x/')"; fi
  if v6; then say "不对  IPv6 漏了，直连出去了"; else say "正常  IPv6 被拦住"; fi
  # 没有 IPv6 的网络里上面那句总是正常，所以再看各段外网地址的路由：都进了 Flow 的网卡才会被它拒绝。
  bad=
  for a in 2001:4860:4860::8888 2400:3200::1 2606:4700:4700::1111 2a00:1450:4001::1; do
    [ "$(route -n get -inet6 $a 2>/dev/null | awk '/interface:/ {print $2}')" = "$out" ] || bad="$bad $a"
  done
  [ -z "$bad" ] && say "正常  IPv6 的路由都进了虚拟网卡" || say "不对  这些 IPv6 地址没有进虚拟网卡：$bad"
  if [ "$(dns)" = "$(cat $dir/dns)" ]; then say "不对  系统 DNS 没有变，还是路由器给的"; else say "正常  系统 DNS 已经被 Flow 接管"; fi
  en=$(cat $dir/card)
  echo "下面抓 10 秒网卡上的数据，要输入开机密码（输入时不显示）"
  sudo -v || exit 1
  rm -f $dir/stop $dir/p53 $dir/p6 $dir/e53 $dir/e6
  # 抓包和停止都放在同一个 root 进程里，免得停不掉。最多抓 60 秒。
  sudo bash -c '
    tcpdump -lni "$1" "port 53" > "$2/p53" 2> "$2/e53" & a=$!
    tcpdump -lni "$1" "ip6 and not icmp6 and not net fe80::/10 and not net ff00::/8" > "$2/p6" 2> "$2/e6" & b=$!
    for i in $(seq 60); do [ -e "$2/stop" ] && break; sleep 1; done
    kill $a $b; wait' _ "$en" "$dir" 2>/dev/null &
  job=$!
  sleep 2
  for n in 1 2 3; do curl -s -o /dev/null -m 5 "https://example$n$RANDOM.com/"; curl -s -o /dev/null -m 5 https://www.apple.com/; done
  sleep 2; touch $dir/stop; wait $job
  # 没抓成时文件也是空的，不能当成没漏。
  grep -q 'listening on' $dir/e53 && grep -q 'listening on' $dir/e6 || { say "不对  抓包没有成功，DNS 和 IPv6 没测到，把 $dir/e53 发来看"; exit 1; }
  n=$(grep -c . $dir/p53); [ "$n" = 0 ] && say "正常  没有 DNS 查询从 $en 漏出去" || say "不对  有 $n 条 DNS 查询从 $en 出去了（可能是解析机场节点，也可能是漏了，把 $dir/p53 发来看）"
  n=$(grep -c . $dir/p6); [ "$n" = 0 ] && say "正常  没有 IPv6 数据从 $en 出去" || say "不对  有 $n 条 IPv6 数据从 $en 出去了"
  gw=$(netstat -rn -f inet | awk -v c="$en" '$1=="default" && $NF==c || $1=="default" && $4==c {print $2; exit}')
  if [ -n "$gw" ]; then ping -c 1 -t 3 "$gw" >/dev/null 2>&1 && say "正常  局域网还能访问（路由器）" || say "注意  路由器没有回应，打开路由器或打印机的页面看看"; fi
  ;;
after)
  say "== 停止后  $(date '+%m-%d %H:%M')"
  [ "$(ip4)" = "$(cat $dir/ip)" ] && say "正常  出口变回原来的 IP" || say "注意  出口和启动前不一样（换过网络就不用管）"
  [ "$(dns)" = "$(cat $dir/dns)" ] && say "正常  系统 DNS 还原了" || say "不对  系统 DNS 没有还原"
  routes inet | diff - $dir/r4 > $dir/d4 && routes inet6 | diff - $dir/r6 > $dir/d6 && say "正常  路由还原了" || say "注意  路由和启动前有差别，把 $dir/d4、$dir/d6 发来看"
  for s in webproxy securewebproxy socksfirewallproxy; do
    networksetup -listallnetworkservices | tail -n +2 | grep -v '^\*' | while read -r name; do
      networksetup -get$s "$name" | tr '\n' ' ' | grep -q 'Enabled: Yes Server: 127.0.0.1 Port: 78[0-9][0-9] ' && echo "$name $s"
    done
  done > $dir/left
  [ -s $dir/left ] && say "注意  系统代理还指着本机：$(tr '\n' ' ' < $dir/left)" || say "正常  系统代理没有残留"
  echo; echo "测完了，把 result.txt 发给我："; cat "$log"
  ;;
log)
  echo "读日志要输入开机密码（输入时不显示）"
  sudo cat "/Library/Application Support/Flow/flow.log" > $dir/raw || { rm -f $dir/raw; exit 1; }
  tail -300 $dir/raw | sed -E 's#[a-z0-9]+://[^ "]+#<网址>#g; s/([0-9]{1,3}\.){3}[0-9]{1,3}/<IP>/g; s/([A-Za-z0-9_-]+\.)+[A-Za-z]{2,}/<域名>/g; s/[A-Za-z0-9+\/=_-]{20,}/<长串>/g' > $dir/flow.log
  rm -f $dir/raw
  echo "好了，存在 $dir/flow.log，共 $(grep -c . $dir/flow.log) 行"
  ;;
*) sed -n '2,7p' "$0" ;;
esac
