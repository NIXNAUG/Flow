#!/bin/bash
# 和 run.ps1 一样，在 Mac / Linux 上跑。在项目目录里运行：bash dev/service-sim/run.sh [只跑哪几种]
S=dev/service-sim; O=build/service-sim; N=io/github/nixnaug/flow; rm -rf "$O"; mkdir -p "$O/cls"
java=()
while IFS= read -r f; do java+=("$f"); done < <(find "$S" -name '*.java')
for f in ProxyService Pairing ChainConfig Nodes Profiles Prefs Alarm Lang Core; do java+=("src/$N/$f.java"); done
javac -encoding UTF-8 -nowarn -d "$O/cls" "${java[@]}" || exit 1
if [ $# = 0 ]; then
  while IFS= read -r c; do set -- "$@" "$c"; done < <(sed -n 's/.*case "\(.*\)": {.*/\1/p' "$S/$N/ServiceSim.java")
fi
i=0
for c in "$@"; do
  i=$((i + 1))
  java -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -Dsim.dir="$PWD/$O/$i" -cp "$O/cls" io.github.nixnaug.flow.ServiceSim "$c" > "$O/$i.txt" 2>&1 &
done
wait
good=0
for ((k = 1; k <= i; k++)); do cat "$O/$k.txt"; if grep -q '全部通过' "$O/$k.txt"; then good=$((good + 1)); fi; done
echo; echo "$good / $i 种情况通过"
[ "$good" = "$i" ]
