<#
.SYNOPSIS
    一键打包 GoodyBox Windows Release 便携热更新包并发布到自建热更新服务端（零停机立即生效）。
    打包核心可执行文件、DLL 钩子、最新 GAH 引擎与网页控制台，计算 SHA-256 并原子更新 manifest.json。

    示例：
      .\scripts\publish-windows.ps1 -ServerHost root@<YOUR_SERVER_IP> -Version 0.8.5 -VersionCode 5 -Notes "UI精修 + E2EE + 手机远程派活"
#>
param(
    [Parameter(Mandatory = $true)]
    [string]$Version,

    [Parameter(Mandatory = $true)]
    [int]$VersionCode,

    [string]$Notes = "",
    [string]$GoodyBoxRepo = (Resolve-Path (Join-Path $PSScriptRoot "..\..\goodybox")).Path,
    [string]$BuildDir = "",
    [string]$ServerHost = $(if ($env:GOODYBOX_SERVER_HOST) { $env:GOODYBOX_SERVER_HOST } else { "root@<YOUR_SERVER_IP>" }),
    [string]$RemoteUpdatesRoot = "/opt/goodybox-sync/updates"
)

$ErrorActionPreference = "Stop"
if (-not $BuildDir) {
    $BuildDir = Join-Path $GoodyBoxRepo "build\Release"
}

$ExePath = Join-Path $BuildDir "GoodyBox.exe"
if (-not (Test-Path $ExePath)) {
    throw "未找到 Windows Release 产物: $ExePath（请先编译 Release）"
}

$StageDir = Join-Path $env:TEMP ("goodybox-win-stage-" + [Guid]::NewGuid().ToString("N").Substring(0, 8))
$OutDir = Join-Path $GoodyBoxRepo "dist"
New-Item -ItemType Directory -Force -Path $StageDir, $OutDir | Out-Null

try {
    Write-Host "==> 1/3 收集 Windows 热更新核心产物 ($BuildDir)" -ForegroundColor Cyan
    $CoreFiles = @("GoodyBox.exe", "GoodyBoxCalendarHook.dll", "goodybox-cli.exe")
    foreach ($f in $CoreFiles) {
        $src = Join-Path $BuildDir $f
        if (Test-Path $src) {
            Copy-Item -Path $src -Destination (Join-Path $StageDir $f) -Force
            Write-Host "    + $f"
        }
    }

    $WebIndex = Join-Path $GoodyBoxRepo "gah\web\index.html"
    if (Test-Path $WebIndex) {
        $WebStage = Join-Path $StageDir "gah\web"
        New-Item -ItemType Directory -Force -Path $WebStage | Out-Null
        Copy-Item -Path $WebIndex -Destination (Join-Path $WebStage "index.html") -Force
        Write-Host "    + gah/web/index.html"
    }

    $GahSrc = Join-Path $GoodyBoxRepo "gah\src"
    if (Test-Path $GahSrc) {
        Copy-Item -Path $GahSrc -Destination (Join-Path $StageDir "gah\src") -Recurse -Force
        Write-Host "    + gah/src/ (完整 GAH 引擎源码)"
    }
    $GahPkg = Join-Path $GoodyBoxRepo "gah\package.json"
    if (Test-Path $GahPkg) {
        Copy-Item -Path $GahPkg -Destination (Join-Path $StageDir "gah\package.json") -Force
        Write-Host "    + gah/package.json"
    }

    $ZipPath = Join-Path $OutDir "GoodyBox-Windows-$Version.zip"
    if (Test-Path $ZipPath) { Remove-Item $ZipPath -Force }
    Write-Host "==> 2/3 压缩打包 -> $ZipPath" -ForegroundColor Cyan
    Compress-Archive -Path (Join-Path $StageDir "*") -DestinationPath $ZipPath -CompressionLevel Optimal

    Write-Host "==> 3/3 推送至自建热更新仓库 ($ServerHost)" -ForegroundColor Cyan
    & (Join-Path $PSScriptRoot "publish-update.ps1") `
        -Platform "windows" `
        -Version $Version `
        -VersionCode $VersionCode `
        -File $ZipPath `
        -Notes $Notes `
        -ServerHost $ServerHost `
        -RemoteUpdatesRoot $RemoteUpdatesRoot
    if ($LASTEXITCODE -ne 0) { throw "publish-update.ps1 执行失败" }
} finally {
    Remove-Item -Path $StageDir -Recurse -Force -ErrorAction SilentlyContinue
}
