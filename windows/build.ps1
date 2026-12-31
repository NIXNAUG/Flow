# 编译 Windows 版。在项目根目录运行：powershell -ExecutionPolicy Bypass -File windows\build.ps1
# 需要 Go 1.27 及以上。装了 NSIS 3 会顺便做安装包。
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot; Set-Location $root
$version = [regex]::Match([IO.File]::ReadAllText("$PSScriptRoot\main.go"), 'version = "([\d.]+)"').Groups[1].Value
$out = "$root\build"; New-Item -ItemType Directory -Force $out | Out-Null
$env:CGO_ENABLED = '0'; $env:GOOS = 'windows'; $env:GOARCH = 'amd64'
& go build -trimpath -buildvcs=false -tags 'with_gvisor no_tailscale no_zerotier no_easytier' -ldflags '-s -w -H windowsgui' -o "$out\Flow.exe" .\windows
if ($LASTEXITCODE) { exit 1 }
"完成 $out\Flow.exe"
$nsis = @("${env:ProgramFiles(x86)}\NSIS\makensis.exe", "$env:ProgramFiles\NSIS\makensis.exe") | Where-Object { Test-Path $_ } | Select-Object -First 1
if (-not $nsis) { '没有找到 NSIS，跳过安装包'; exit 0 }
& $nsis /INPUTCHARSET UTF8 /V2 "/DVERSION=$version" "/DEXE=$out\Flow.exe" "/DOUT=$out\Flow-Setup-$version.exe" "$PSScriptRoot\setup.nsi"
if ($LASTEXITCODE) { exit 1 }
"完成 $out\Flow-Setup-$version.exe"
