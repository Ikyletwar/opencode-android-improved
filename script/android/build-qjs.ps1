#!/usr/bin/env pwsh
# Builds the QuickJS (`qjs`) executable for both Android ABIs and drops it in
# .cache/qjs/<abi>/qjs, ready for staging by stage-engine.ps1.
#
# The binary is optional: if it is absent, stage-engine.ps1 warns and only skips
# libqjs.so. runJs() then reports a real isError instead of faking the capability.
#
# quickjs-ng is pinned to $QuickJsTag. Sources are kept in .cache/qjs; only the
# first build needs a network connection, and no Gradle dependency is added.
#
# Gate: e_machine must match the ABI and every PT_LOAD p_align must be >= 0x4000,
# exactly like build-tools.ps1 (Android 15+ can run a 16 KB kernel).
#
# Usage:
#   ./script/android/build-qjs.ps1
#   ./script/android/build-qjs.ps1 -Abi arm64-v8a

param(
    [ValidateSet("arm64-v8a", "x86_64", "all")][string]$Abi = "all",
    [string]$RepoRoot = (Resolve-Path "$PSScriptRoot/../..").Path
)

$ErrorActionPreference = "Stop"

$QuickJsTag = "v0.11.0"
$AndroidApi = "29"

$sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { "$env:LOCALAPPDATA\Android\Sdk" }
$ndkRoot = Join-Path $sdk "ndk"
$ndk = Get-ChildItem $ndkRoot -Directory |
    Where-Object { $_.Name -like "29.*" } |
    Sort-Object Name -Descending |
    Select-Object -First 1
if (-not $ndk) { throw "NDK 29.x not found under $ndkRoot. Only NDK 29 aligns to 16 KB by default." }

$toolchain = "$($ndk.FullName)/build/cmake/android.toolchain.cmake".Replace('\', '/')
if (-not (Test-Path $toolchain)) { throw "CMake toolchain not found: $toolchain" }

$targets = if ($Abi -eq "all") { @("arm64-v8a", "x86_64") } else { @($Abi) }

function Get-AbiConfig([string]$name) {
    if ($name -eq "arm64-v8a") { return @{ Machine = 0xB7 } }
    return @{ Machine = 0x3E }
}

# --- sources -----------------------------------------------------------------

$src = Join-Path $RepoRoot ".cache/qjs"
if (-not (Test-Path (Join-Path $src "CMakeLists.txt"))) {
    New-Item -ItemType Directory -Force -Path $src | Out-Null
    Write-Host "fetching quickjs-ng $QuickJsTag into $src"
    if (Get-Command git -ErrorAction SilentlyContinue) {
        & git clone --depth 1 --branch $QuickJsTag https://github.com/quickjs-ng/quickjs.git $src
        if ($LASTEXITCODE -ne 0) { throw "git clone of quickjs-ng failed" }
    }
    else {
        $tarball = Join-Path $RepoRoot ".cache/quickjs-$QuickJsTag.tar.gz"
        if (-not (Test-Path $tarball)) {
            Invoke-WebRequest "https://github.com/quickjs-ng/quickjs/archive/refs/tags/$QuickJsTag.tar.gz" -OutFile $tarball -UseBasicParsing
        }
        & tar.exe -xzf $tarball -C (Join-Path $RepoRoot ".cache")
        Move-Item (Join-Path $RepoRoot ".cache/quickjs-$($QuickJsTag.TrimStart('v'))") $src -Force
    }
}

function Assert-Elf([string]$path, $cfg) {
    $bytes = [System.IO.File]::ReadAllBytes($path)
    if (-not ($bytes[0] -eq 0x7F -and $bytes[1] -eq 0x45 -and $bytes[2] -eq 0x4C -and $bytes[3] -eq 0x46)) {
        throw "not an ELF file: $path"
    }
    if ($bytes[4] -ne 2) { throw "not ELF64: $path" }

    $machine = [BitConverter]::ToUInt16($bytes, 18)
    if ($machine -ne $cfg.Machine) {
        throw "architecture mismatch: $path e_machine=0x$('{0:X}' -f $machine), expected 0x$('{0:X}' -f $cfg.Machine)"
    }

    $phoff = [BitConverter]::ToUInt64($bytes, 32)
    $phentsize = [BitConverter]::ToUInt16($bytes, 54)
    $phnum = [BitConverter]::ToUInt16($bytes, 56)
    for ($i = 0; $i -lt $phnum; $i++) {
        $o = [int]$phoff + $i * $phentsize
        if ([BitConverter]::ToUInt32($bytes, $o) -eq 1) {
            $align = [BitConverter]::ToUInt64($bytes, $o + 48)
            if ($align -lt 0x4000) {
                throw "$path has a PT_LOAD segment with p_align=0x$('{0:X}' -f $align); needs 0x4000 for 16 KB page sizes"
            }
        }
    }
}

# --- main --------------------------------------------------------------------

foreach ($abi in $targets) {
    $cfg = Get-AbiConfig $abi
    $build = Join-Path $RepoRoot ".cache/qjs/build-$abi"
    $out = Join-Path $RepoRoot ".cache/qjs/$abi"
    New-Item -ItemType Directory -Force -Path $out | Out-Null

    Write-Host "`n=== quickjs-ng $QuickJsTag / $abi ==="
    & cmake -B $build -S $src -G Ninja `
        "-DCMAKE_TOOLCHAIN_FILE=$toolchain" `
        "-DANDROID_ABI=$abi" `
        "-DANDROID_PLATFORM=android-$AndroidApi" `
        "-DCMAKE_BUILD_TYPE=Release" `
        "-DCMAKE_EXE_LINKER_FLAGS=-Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384"
    if ($LASTEXITCODE -ne 0) { throw "cmake configure failed for $abi" }

    & ninja -C $build qjs
    if ($LASTEXITCODE -ne 0) { throw "ninja build failed for $abi" }

    $built = Join-Path $build "qjs"
    $dest = Join-Path $out "qjs"
    Copy-Item $built $dest -Force
    Assert-Elf $dest $cfg
    $mb = [math]::Round((Get-Item $dest).Length / 1MB, 2)
    Write-Host ("  qjs {0,-10} {1,6} MB  16 KB aligned, e_machine=0x{2:X}" -f $abi, $mb, $cfg.Machine)
}

Write-Host "`nqjs built into .cache/qjs/<abi>/qjs"
Write-Host "next: ./script/android/stage-engine.ps1 -Abi <abi> -Source <opencode>"
