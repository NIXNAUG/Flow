# 在电脑上跑真的 ProxyService，核心和安卓系统是假的。在项目目录里运行：powershell -ExecutionPolicy Bypass -File dev\service-sim\run.ps1
# 按真实时间，各种情况同时跑，大约一分钟。
param([string[]]$Only)
$root = Split-Path (Split-Path $PSScriptRoot); $o = "$root\build\service-sim"; $n = 'io\github\nixnaug\flow'; $utf8 = New-Object Text.UTF8Encoding $false
if (Test-Path $o) { Remove-Item $o -Recurse -Force }
New-Item -ItemType Directory -Force "$o\cls" | Out-Null
$java = @(Get-ChildItem $PSScriptRoot -Recurse -Filter *.java | ForEach-Object FullName)
foreach ($f in 'ProxyService', 'Pairing', 'ChainConfig', 'Nodes', 'Profiles', 'Prefs', 'Alarm', 'Lang') { $java += "$root\src\$n\$f.java" }
# Windows 上改名不能盖掉已有的文件，安卓可以。
$core = [IO.File]::ReadAllText("$root\src\$n\Core.java", $utf8).Replace('if (!part.renameTo(file))', 'file.delete(); if (!part.renameTo(file))')
[IO.File]::WriteAllText("$o\Core.java", $core, $utf8); $java += "$o\Core.java"
& javac -encoding UTF-8 -nowarn -d "$o\cls" $java
if ($LASTEXITCODE) { exit 1 }
if (-not $Only) { $Only = [regex]::Matches([IO.File]::ReadAllText("$PSScriptRoot\$n\ServiceSim.java", $utf8), 'case "([^"]+)": \{') | ForEach-Object { $_.Groups[1].Value } }
$bad = 0; $i = 0
$runs = foreach ($c in $Only) {
    $i++
    Start-Process java -ArgumentList '-Dfile.encoding=UTF-8', '-Dstdout.encoding=UTF-8', "`"-Dsim.dir=$o\$i`"", '-cp', "`"$o\cls`"", 'io.github.nixnaug.flow.ServiceSim', "`"$c`"" -RedirectStandardOutput "$o\$i.txt" -RedirectStandardError "$o\$i.err" -WindowStyle Hidden -PassThru
}
foreach ($p in $runs) { if (-not $p.WaitForExit(150000)) { $p.Kill() } }
for ($k = 1; $k -le $i; $k++) {
    $t = [IO.File]::ReadAllText("$o\$k.txt", $utf8); $e = [IO.File]::ReadAllText("$o\$k.err", $utf8).Trim()
    $t.Trim(); if ($e) { $e }
    if ($t -notmatch '全部通过') { $bad++ }
}
"`n$($i - $bad) / $i 种情况通过"
exit $bad
