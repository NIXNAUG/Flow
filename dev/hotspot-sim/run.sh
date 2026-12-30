#!/bin/sh
# 用假的安卓系统服务测热点逻辑（Linux / Mac / WSL）。在项目目录里运行：sh dev/hotspot-sim/run.sh
set -e
S=dev/hotspot-sim; O=build/sim; A=src/io/github/nixnaug/flow; rm -rf $O; mkdir -p $O/src $O/cls
cp -r $S/android $S/io $S/rikka $O/src/
cp $A/Share.java $A/Lang.java $O/src/io/github/nixnaug/flow/
sed "s#/system/bin/dumpsys#$PWD/$S/dumpsys#; s/ORPHAN_MILLIS = 120000/ORPHAN_MILLIS = 3000/" $A/HotspotShell.java > $O/src/io/github/nixnaug/flow/HotspotShell.java
chmod +x $S/dumpsys
javac -encoding UTF-8 -nowarn -d $O/cls $(find $O/src -name '*.java')
java -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -cp $O/cls io.github.nixnaug.flow.${1:-Sim2}
