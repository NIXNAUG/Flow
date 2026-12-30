# 在 Windows 上测热点逻辑，用假的安卓系统服务。在项目目录里运行：powershell -ExecutionPolicy Bypass -File dev\hotspot-sim\run.ps1 Sim3
param([string]$Which = 'Sim3')
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path "$PSScriptRoot\..\..").Path; $o = "$root\build\sim-$Which"; $u = New-Object Text.UTF8Encoding $false
if (Test-Path $o) { Remove-Item $o -Recurse -Force }
New-Item -ItemType Directory -Force "$o\src", "$o\cls" | Out-Null
foreach ($d in 'android', 'io', 'rikka') { Copy-Item "$PSScriptRoot\$d" "$o\src" -Recurse }
Copy-Item "$root\src\io\github\nixnaug\flow\Share.java" "$o\src\io\github\nixnaug\flow"
Copy-Item "$root\src\io\github\nixnaug\flow\Lang.java" "$o\src\io\github\nixnaug\flow"
$j = "$o\".Replace('\', '\\')
$t = [IO.File]::ReadAllText("$root\src\io\github\nixnaug\flow\HotspotShell.java", $u)
[IO.File]::WriteAllText("$o\src\io\github\nixnaug\flow\HotspotShell.java", $t.Replace('/system/bin/dumpsys', $j + 'dumpsys.cmd').Replace('ORPHAN_MILLIS = 120000', 'ORPHAN_MILLIS = 3000'), $u)
$y = "$o\src\android\net\Sys.java"
[IO.File]::WriteAllText($y, [IO.File]::ReadAllText($y, $u).Replace('/tmp/tether', $j + 'tether'), $u)
[IO.File]::WriteAllText("$o\dumpsys.cmd", "@type `"$o\tether`"", $u)
& javac -encoding UTF-8 -nowarn -d "$o\cls" (Get-ChildItem "$o\src" -Recurse -Filter *.java | ForEach-Object FullName)
if ($LASTEXITCODE) { exit 1 }
& java '-Dfile.encoding=UTF-8' '-Dstdout.encoding=UTF-8' -cp "$o\cls" "io.github.nixnaug.flow.$Which"
exit $LASTEXITCODE