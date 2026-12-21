# 生成官方资源包（开发交付物，不是 App 功能）
#
# 用法：
#   powershell -File tools/make-packs.ps1 -Which zh
#   powershell -File tools/make-packs.ps1 -Which zh,en,uniform,9day
#
# 输入：app/src/plans/*/assets/plans/*.json + app/src/media/*
# 输出：-OutDir 下的 bambi-<name>.zip
#
# 结构（见 docs/资源包拆分与导入收尾-交接.md §2.3 / §2.4）：
#   音频包：pack.json + blobs/<sha1前16位>.mp3
#   壁纸包：pack.json + uniform/<name>.jpg|png
#
# 关键规则：
#   · 官方音频包 pack.json 带 official=true 与内置 id（20day / 20day-en / slavedoll9）
#   · 同名 blob 只写一次（中英共用的 6 首天然会重复）
#   · 不压缩 mp3/jpg（已经压过，再压只花时间）
#   · 结尾打印每个包的条目数与大小，方便对账

param(
    [string[]]$Which = @("zh"),
    [string]$OutDir = "",
    [string]$Version = "6.85"
)

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
if (-not $OutDir) { $OutDir = Join-Path $root "dist" }
$appSrc = Join-Path $root "app\src"
$media = Join-Path $appSrc "media"

Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem

function New-Zip($path) {
    if (Test-Path $path) { Remove-Item $path -Force }
    return [System.IO.Compression.ZipFile]::Open($path, [System.IO.Compression.ZipArchiveMode]::Create)
}

function Add-Entry($zip, $name, $file) {
    $e = $zip.CreateEntry($name, [System.IO.Compression.CompressionLevel]::NoCompression)
    $out = $e.Open()
    $in = [System.IO.File]::OpenRead($file)
    try { $in.CopyTo($out, 1MB) } finally { $in.Dispose(); $out.Dispose() }
}

function Add-Json($zip, $name, $obj) {
    $e = $zip.CreateEntry($name, [System.IO.Compression.CompressionLevel]::NoCompression)
    $out = $e.Open()
    $bytes = [System.Text.Encoding]::UTF8.GetBytes(($obj | ConvertTo-Json -Depth 12))
    try { $out.Write($bytes, 0, $bytes.Length) } finally { $out.Dispose() }
}

function Find-Blob($name) {
    foreach ($d in @("cn20", "shared", "en20", "dualplans")) {
        $p = Join-Path $media "$d\blobs\$name"
        if (Test-Path $p) { return $p }
    }
    return $null
}

function Get-BlobHash($path) {
    # blob 必须按**内容**命名：<sha1 前 16 位>.<ext>
    # 之前直接沿用源文件名，结果中文包的旧名字与内容对不上（审计时 37/43 不符）。
    $sha = [System.Security.Cryptography.SHA1]::Create()
    $fs = [System.IO.File]::OpenRead($path)
    try { $h = $sha.ComputeHash($fs) } finally { $fs.Dispose(); $sha.Dispose() }
    return ((($h | ForEach-Object { $_.ToString('x2') }) -join '').Substring(0, 16))
}

function Build-AudioPack($planJson, $id, $zipName, $name, $desc) {
    $plan = Get-Content $planJson -Raw -Encoding UTF8 | ConvertFrom-Json
    $out = Join-Path $OutDir $zipName
    New-Item -ItemType Directory -Force -Path $OutDir | Out-Null
    $zip = New-Zip $out
    try {
        $days = @()
        $copied = New-Object System.Collections.Generic.HashSet[string]
        $missing = @()
        foreach ($d in $plan.days) {
            $tracks = @()
            foreach ($t in $d.tracks) {
                $src = Find-Blob $t.blob
                if ($null -eq $src) { $missing += $t.blob; continue }
                $ext = [System.IO.Path]::GetExtension($src).TrimStart('.').ToLower()
                if (-not $ext) { $ext = "mp3" }
                $blobName = (Get-BlobHash $src) + "." + $ext
                if (-not $copied.Contains($blobName)) {
                    Add-Entry $zip "blobs/$blobName" $src
                    [void]$copied.Add($blobName)
                }
                $tracks += [ordered]@{ file = "blobs/$blobName"; display = $t.display }
            }
            $dayTitle = $d.title
            if ([string]::IsNullOrWhiteSpace($dayTitle)) { $dayTitle = "Day $($days.Count + 1)" }
            $days += [ordered]@{ title = $dayTitle; tracks = $tracks }
        }
        $meta = [ordered]@{
            schema = 1; kind = "audio"; official = $true; id = $id; version = $Version
            name = $name; description = $desc; days = $days
        }
        Add-Json $zip "pack.json" $meta
        "  $zipName : $($days.Count) 天 / $(($days | ForEach-Object { $_.tracks.Count } | Measure-Object -Sum).Sum) 首 / $($copied.Count) 个 blob"
        if ($missing.Count -gt 0) { "  !! 缺 blob: $($missing -join ', ')" }
    } finally { $zip.Dispose() }
}

function Build-UniformPack() {
    $out = Join-Path $OutDir "bambi-uniform.zip"
    New-Item -ItemType Directory -Force -Path $OutDir | Out-Null
    $zip = New-Zip $out
    try {
        $dir = Join-Path $media "uniform"
        $files = Get-ChildItem $dir -File | Where-Object { $_.Extension -match '^\.(jpg|jpeg|png)$' }
        foreach ($f in $files) { Add-Entry $zip "uniform/$($f.Name)" $f.FullName }
        Add-Json $zip "pack.json" ([ordered]@{ schema = 1; kind = "uniform"; official = $true; version = $Version; id = "uniform"; name = "Uniform wallpapers" })
        "  bambi-uniform.zip : $($files.Count) 张"
    } finally { $zip.Dispose() }
}

$cnPlans = Join-Path $appSrc "plans\cn20\assets\plans"
$enPlans = Join-Path $appSrc "plans\en20\assets\plans"
$dualPlans = Join-Path $appSrc "plans\dualplans\assets\plans"

foreach ($w in $Which) {
    switch ($w) {
        "zh" { Build-AudioPack (Join-Path $cnPlans "20day.json") "20day" "bambi-20day-zh.zip" "20 天计划" "20 天计划中文音频包" }
        "en" { Build-AudioPack (Join-Path $enPlans "20day-en.json") "20day-en" "bambi-20day-en.zip" "20 Day Takeover" "English 20-day audio pack" }
        "9day" { Build-AudioPack (Join-Path $dualPlans "slavedoll9.json") "slavedoll9" "bambi-slavedoll9-zh.zip" "Slavedoll 9 日" "9 日计划中文音频包" }
        "uniform" { Build-UniformPack }
        default { "未知的包类型: $w" }
    }
}

Get-ChildItem $OutDir -Filter "bambi-*.zip" | ForEach-Object {
    "{0}  {1:N2} GB  sha256={2}" -f $_.Name, ($_.Length / 1GB), (Get-FileHash $_.FullName -Algorithm SHA256).Hash.Substring(0, 16)
}
