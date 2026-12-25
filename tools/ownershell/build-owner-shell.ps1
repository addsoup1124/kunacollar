param(
    [string]$JdkHome = "",
    [string]$BuildToolsDir = "",
    [string]$OutFile = "",
    [switch]$VerifyOnly
)

$ErrorActionPreference = 'Stop'
$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$workspace = (Resolve-Path (Join-Path $PSScriptRoot '..\..\..')).Path
$toolchain = Join-Path $workspace '_toolchain'
if (-not $JdkHome) {
    $JdkHome = if ($env:JAVA_HOME) { $env:JAVA_HOME } else { Join-Path $toolchain 'jdk' }
}
if (-not $BuildToolsDir) {
    $BuildToolsDir = if ($env:BAMBI_BUILD_TOOLS) { $env:BAMBI_BUILD_TOOLS } else { Join-Path $toolchain 'android-sdk\build-tools\36.1.0' }
}
if (-not $OutFile) { $OutFile = Join-Path $repoRoot 'app\src\main\assets\owner_shell.jar' }
$OutFile = [IO.Path]::GetFullPath($OutFile)

$javac = Join-Path $JdkHome 'bin\javac.exe'
$jar = Join-Path $JdkHome 'bin\jar.exe'
$d8 = Join-Path $BuildToolsDir 'd8.bat'
foreach ($tool in @($javac, $jar, $d8)) {
    if (-not (Test-Path -LiteralPath $tool)) { throw "tool not found: $tool" }
}
$src = Join-Path $PSScriptRoot 'RefreshSetup.java'
if (-not (Test-Path -LiteralPath $src)) { throw "source not found: $src" }

$tmp = Join-Path ([IO.Path]::GetTempPath()) ("bambi-owner-shell-" + [Guid]::NewGuid().ToString('N'))
$classes = Join-Path $tmp 'classes'
$dexOut = Join-Path $tmp 'dex'
$built = Join-Path $tmp 'owner_shell.jar'
New-Item -ItemType Directory -Force -Path $classes, $dexOut | Out-Null
$oldJavaHome = $env:JAVA_HOME
try {
    $env:JAVA_HOME = $JdkHome
    & $javac -encoding UTF-8 --release 8 -d $classes $src
    if ($LASTEXITCODE -ne 0) { throw "javac failed ($LASTEXITCODE)" }
    & $d8 --min-api 31 --output $dexOut (Join-Path $classes 'RefreshSetup.class')
    if ($LASTEXITCODE -ne 0) { throw "d8 failed ($LASTEXITCODE)" }
    $dex = Join-Path $dexOut 'classes.dex'
    if (-not (Test-Path -LiteralPath $dex)) { throw 'd8 did not produce classes.dex' }
    # Fixed entry timestamp; same JDK 17.0.20.1 + build-tools 36.1.0 yields a reproducible jar.
    & $jar --create --file $built --no-manifest --date=2026-01-01T00:00:00Z -C $dexOut classes.dex
    if ($LASTEXITCODE -ne 0) { throw "jar failed ($LASTEXITCODE)" }

    $builtHash = (Get-FileHash -LiteralPath $built -Algorithm SHA256).Hash
    $dexHash = (Get-FileHash -LiteralPath $dex -Algorithm SHA256).Hash
    Write-Output "owner_shell.dex SHA-256: $dexHash"
    Write-Output "owner_shell.jar SHA-256: $builtHash (size=$((Get-Item -LiteralPath $built).Length))"
    if ($VerifyOnly) {
        if (-not (Test-Path -LiteralPath $OutFile)) { throw "asset missing: $OutFile" }
        $actual = (Get-FileHash -LiteralPath $OutFile -Algorithm SHA256).Hash
        if ($actual -ne $builtHash) {
            throw "owner_shell.jar hash mismatch: expected(built)=$builtHash actual=$actual; run script without -VerifyOnly to update"
        }
        Write-Output "VERIFY OK: $OutFile matches reproducible build"
    } else {
        New-Item -ItemType Directory -Force -Path (Split-Path -Parent $OutFile) | Out-Null
        Copy-Item -LiteralPath $built -Destination $OutFile -Force
        Write-Output "WROTE: $OutFile"
    }
} finally {
    $env:JAVA_HOME = $oldJavaHome
    Remove-Item -LiteralPath $tmp -Recurse -Force -ErrorAction SilentlyContinue
}
