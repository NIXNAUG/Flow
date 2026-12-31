# 重新生成 assets\THIRD_PARTY.txt。换了依赖才需要运行：
#   powershell -ExecutionPolicy Bypass -File tools\licenses.ps1 -Exe build\Flow.exe -Core libclash.so -Mac build\Flow-darwin
# 有哪些组件从编好的程序里读，许可从各模块自带的文件里取，不手写。
param([Parameter(Mandatory)][string]$Exe, [Parameter(Mandatory)][string]$Core, [Parameter(Mandatory)][string]$Mac)
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot; $u = New-Object Text.UTF8Encoding $false; $nl = "`n"
[Console]::OutputEncoding = [Text.Encoding]::UTF8
$use = [ordered]@{}
foreach ($pair in @(@($Exe, 'Windows'), @($Core, 'Android'), @($Mac, 'macOS'))) {
    $last = ''
    foreach ($line in & go version -m $pair[0]) {
        $c = $line.Trim() -split "`t"
        if ($c[0] -eq 'dep') { $last = "$($c[1])@$($c[2])" }
        elseif ($c[0] -eq '=>') { $use.Remove($last); $last = "$($c[1])@$($c[2])" }
        else { continue }
        if ($last -notmatch '@v') { continue }
        if (-not $use.Contains($last)) { $use[$last] = $pair[1] } elseif ($use[$last] -notmatch $pair[1]) { $use[$last] += ', ' + $pair[1] }
    }
}
if ($use.Count -lt 20) { throw '没有读到模块列表' }
$cache = & go env GOMODCACHE
$esc = { param($s) [regex]::Replace($s, '[A-Z]', { param($m) '!' + $m.Value.ToLower() }) }
$names = '^(LICEN[SC]E|COPYING|COPYRIGHT|NOTICE|PATENTS|UNLICENSE)([-._].*)?$'
# 相同的许可全文只写一次。
$texts = [ordered]@{}; $none = @()
$add = { param($who, $text) $t = $text.Replace("`r`n", $nl).Trim(); if (-not $texts.Contains($t)) { $texts[$t] = New-Object Collections.ArrayList }; [void]$texts[$t].Add($who) }
$i = 0
foreach ($m in @($use.Keys | Sort-Object)) {
    $i++; $dir = Join-Path $cache (& $esc $m)
    if (-not (Test-Path -LiteralPath $dir)) {
        $env:GOFLAGS = '-mod=mod'; $got = & go mod download -json $m | ConvertFrom-Json; $dir = $got.Dir
        if (-not $dir) { $none += "$m（下载不到）"; continue }
    }
    $files = @(Get-ChildItem -LiteralPath $dir -Recurse -File | Where-Object { $_.Name -match $names -and $_.Extension -notin '.go', '.py' -and $_.FullName -notmatch '\\(testdata|node_modules)\\' })
    if (-not $files) { $none += $m; continue }
    foreach ($f in $files) {
        $at = $f.FullName.Substring($dir.Length + 1).Replace('\', '/')
        & $add "$m  [$($use[$m])]$(if ($at -match '/') { "  $at" })" ([IO.File]::ReadAllText($f.FullName, $u))
    }
}
& $add 'Go 标准库 / Go standard library  [Windows, Android, macOS]' ([IO.File]::ReadAllText("$(& go env GOROOT)\LICENSE", $u))
& $add 'jsQR 1.4.0  https://github.com/cozmo/jsQR  [Windows, Android, macOS]' ([IO.File]::ReadAllText("$root\third\jsqr\LICENSE", $u))
& $add 'Wintun（官方编译的 wintun.dll / official wintun.dll）  https://www.wintun.net  [Windows]' ([IO.File]::ReadAllText("$root\third\wintun\LICENSE", $u))
& $add 'country-flag-icons 1.6.22  https://gitlab.com/catamphetamine/country-flag-icons  [Windows, Android, macOS]' ([IO.File]::ReadAllText("$root\third\country-flag-icons\LICENSE", $u))
$bar = '=' * 72; $b = New-Object Text.StringBuilder
[void]$b.Append("Flow 使用的第三方组件和它们的许可${nl}Third-party components in Flow and their licenses$nl$nl")
[void]$b.Append("Flow 本身以 GPL-3.0 许可发布 / Flow itself is released under GPL-3.0:${nl}https://github.com/NIXNAUG/Flow/blob/main/LICENSE$nl$nl")
[void]$b.Append("安卓版的代理核心 libclash.so 取自 FlClash 0.9.5，未修改（GPL-3.0）。${nl}The Android proxy core libclash.so comes from FlClash 0.9.5, unmodified (GPL-3.0):${nl}https://github.com/chen08209/FlClash$nl${nl}各平台的代理核心都是 mihomo（GPL-3.0），用的是 FlClash 的分支 / The proxy core on every platform is mihomo (GPL-3.0), in FlClash's fork:${nl}https://github.com/MetaCubeX/mihomo${nl}https://github.com/chen08209/Clash.Meta$nl$nl")
if ($none) { [void]$b.Append("以下组件没有自带许可文件 / No license file is included in these components:$nl" + (($none | ForEach-Object { "- $_" }) -join $nl) + "$nl$nl") }
foreach ($t in $texts.Keys) { [void]$b.Append("$bar$nl" + ((@($texts[$t]) | Sort-Object -Unique) -join $nl) + "$nl$bar$nl$nl$t$nl$nl") }
[IO.File]::WriteAllText("$root\assets\THIRD_PARTY.txt", $b.ToString(), $u)
"$($use.Count) 个模块，$($texts.Count) 份许可，$([int]($b.Length / 1024)) KB；没有许可文件的：$($none -join '; ')"
