<#
一键修复 Bambi 的侧载“受限设置”/无障碍被系统关掉的问题（需要 USB 调试或无线 ADB 已授权）。

做的事：
  1. 检查 Bambi 已安装；
  2. 通过 shell 把 app op ACCESS_RESTRICTED_SETTINGS 设为 allow；
  3. 把 BambiAccessibilityService 加进 secure 的 enabled_accessibility_services（保留已有其他服务）；
  4. 打开 accessibility_enabled；
  5. 把 Bambi 加入电池优化白名单；
  6. 读回并确认。

注意：这是电脑侧 ADB 修复脚本，不是 App 内自动执行。Android 不允许普通 App 自己打开自己的无障碍服务；
必须先有一次已授权的 ADB 连接（USB 或无线调试配对）。

用法（PowerShell）：
  .\tools\fix-bambi-a11y.ps1
  .\tools\fix-bambi-a11y.ps1 -Serial YOUR_DEVICE_SERIAL
  .\tools\fix-bambi-a11y.ps1 -Adb 'C:\platform-tools\adb.exe'
#>
param(
    [string]$Serial = "",
    [string]$Package = "com.local.bambi",
    [string]$Service = "com.local.bambi/com.local.bambi.immersive.BambiAccessibilityService",
    [string]$Adb = ""
)

$ErrorActionPreference = "Stop"

if (-not $Adb) {
    $candidates = @(
        "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe"
    )
    $Adb = $candidates | Where-Object { Test-Path -LiteralPath $_ } | Select-Object -First 1
    if (-not $Adb) {
        $cmd = Get-Command adb.exe -ErrorAction SilentlyContinue
        if ($cmd) { $Adb = $cmd.Source }
    }
}
if (-not $Adb -or -not (Test-Path -LiteralPath $Adb)) {
    throw "找不到 adb.exe；请用 -Adb 指定完整路径。"
}

function Invoke-Adb {
    param([Parameter(ValueFromRemainingArguments = $true)][string[]]$Arguments)
    $base = @()
    if ($Serial) { $base += @("-s", $Serial) }
    $out = & $Adb @base @Arguments 2>&1
    if ($LASTEXITCODE -ne 0) {
        throw "adb 失败（$LASTEXITCODE）：$($Arguments -join ' ')\n$($out -join "`n")"
    }
    return ($out | Out-String).Trim()
}

Invoke-Adb wait-for-device | Out-Null

$path = Invoke-Adb shell pm path $Package
if ($path -notmatch '^package:') {
    throw "手机上没有安装 $Package（$path）"
}

Write-Host "[1/5] 允许受限设置 (ACCESS_RESTRICTED_SETTINGS)…"
Invoke-Adb shell cmd appops set $Package ACCESS_RESTRICTED_SETTINGS allow | Out-Null

Write-Host "[2/5] 写入 enabled_accessibility_services（保留现有其他服务）…"
$current = Invoke-Adb shell settings get secure enabled_accessibility_services
$current = ($current -split "`n" | Select-Object -First 1).Trim()
if ($current -eq "null") { $current = "" }
$items = @()
if ($current) {
    $items = $current -split ':' | Where-Object { $_ -and $_ -ne $Service }
}
$newList = (@($Service) + $items) -join ':'
Invoke-Adb shell settings put secure enabled_accessibility_services $newList | Out-Null

Write-Host "[3/5] 打开 accessibility_enabled…"
Invoke-Adb shell settings put secure accessibility_enabled 1 | Out-Null

Write-Host "[4/5] 加入电池优化白名单（减少 HyperOS 后台管控）…"
try {
    Invoke-Adb shell dumpsys deviceidle whitelist "+$Package" | Out-Null
} catch {
    Write-Warning "电池白名单写入失败，可手动到应用信息 → 省电策略设为无限制。"
}

Write-Host "[5/5] 读回验证…"
$op = Invoke-Adb shell cmd appops get $Package ACCESS_RESTRICTED_SETTINGS
$after = Invoke-Adb shell settings get secure enabled_accessibility_services
$enabled = Invoke-Adb shell settings get secure accessibility_enabled

Write-Host "  appop: $op"
Write-Host "  accessibility_enabled: $enabled"
Write-Host "  services: $after"

if ($after -notmatch [regex]::Escape($Service)) {
    throw "写入后没有在 enabled_accessibility_services 里看到 $Service；可能被系统/HyperOS 拦截了。"
}
if ($op -notmatch 'allow') {
    throw "ACCESS_RESTRICTED_SETTINGS 没有读回 allow：$op"
}
Write-Host "完成。若仍被 HyperOS 安全扫描立刻关闭，再把 Bambi 设为自启动/省电无限制并在最近任务锁定。"
