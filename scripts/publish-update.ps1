<#
.SYNOPSIS
    向自建热更新主机发布 Windows 桌面端或 Android 移动端热更新包（零停机立即生效）。
    示例：
      .\scripts\publish-update.ps1 -ServerHost root@<YOUR_SERVER_IP> -Platform android -Version 0.8.1 -VersionCode 3 -File ..\goodybox-mobile\app\build\outputs\apk\debug\app-debug.apk -Notes "新增自托管热更新"
      .\scripts\publish-update.ps1 -ServerHost root@<YOUR_SERVER_IP> -Platform windows -Version 0.8.4 -VersionCode 4 -File ..\goodybox\dist\GoodyBox-Windows-0.8.4.zip -Notes "UI 与同步优化"
#>
param(
    [Parameter(Mandatory = $true)]
    [ValidateSet("windows", "android")]
    [string]$Platform,

    [Parameter(Mandatory = $true)]
    [string]$Version,

    [Parameter(Mandatory = $true)]
    [int]$VersionCode,

    [Parameter(Mandatory = $true)]
    [string]$File,

    [string]$Notes = "",
    [string]$ServerHost = $(if ($env:GOODYBOX_SERVER_HOST) { $env:GOODYBOX_SERVER_HOST } else { "root@<YOUR_SERVER_IP>" }),
    [string]$RemoteUpdatesRoot = "/opt/goodybox-sync/updates"
)

$ErrorActionPreference = "Stop"
if ($ServerHost -like "*<YOUR_SERVER_IP>*") {
    throw "请通过 -ServerHost 或环境变量 GOODYBOX_SERVER_HOST 指定真实服务器地址（如 root@203.0.113.10）"
}
$Resolved = (Resolve-Path $File).Path
$Ext = [IO.Path]::GetExtension($Resolved)
$SafeName = if ($Platform -eq "android") {
    "GoodyBox-Mobile-$Version$Ext"
} elseif ($Ext -ieq ".zip") {
    "GoodyBox-Windows-$Version$Ext"
} else {
    "GoodyBox-Setup-$Version$Ext"
}
$Sha256 = (Get-FileHash -Path $Resolved -Algorithm SHA256).Hash.ToLowerInvariant()
$Size = (Get-Item $Resolved).Length
$PublishedAt = (Get-Date).ToString("yyyy-MM-ddTHH:mm:sszzz")

$ManifestObj = [ordered]@{
    platform    = $Platform
    version     = $Version
    versionCode = $VersionCode
    filename    = $SafeName
    sha256      = $Sha256
    size        = $Size
    notes       = $Notes
    publishedAt = $PublishedAt
}
$TmpManifest = Join-Path $env:TEMP "goodybox-manifest-$Platform.json"
[IO.File]::WriteAllText($TmpManifest, ($ManifestObj | ConvertTo-Json -Depth 4), [Text.UTF8Encoding]::new($false))

$RemoteDir = "$RemoteUpdatesRoot/$Platform"
Write-Host "==> 上传 $SafeName ($Size bytes, sha256=$($Sha256.Substring(0,12))...)" -ForegroundColor Cyan
ssh $ServerHost "mkdir -p $RemoteDir"
scp $Resolved "${ServerHost}:$RemoteDir/$SafeName.tmp"
scp $TmpManifest "${ServerHost}:$RemoteDir/manifest.json.tmp"
Remove-Item $TmpManifest -ErrorAction SilentlyContinue

# 先原子落安装包再原子替换 manifest.json，确保客户端绝不会读到半截文件
$ActivateCmd = @"
set -euo pipefail
mv -f "$RemoteDir/$SafeName.tmp" "$RemoteDir/$SafeName"
mv -f "$RemoteDir/manifest.json.tmp" "$RemoteDir/manifest.json"
chown -R goodybox:goodybox "$RemoteDir"
chmod 640 "$RemoteDir/$SafeName" "$RemoteDir/manifest.json"
echo "PUBLISHED: $Platform $Version ($SafeName)"
"@
$ActivateCmd | ssh $ServerHost "tr -d '\r' | bash -s"
if ($LASTEXITCODE -ne 0) { throw "发布激活失败" }
Write-Host "==> 热更新发布成功，双端客户端检查更新即可即时拉取！" -ForegroundColor Green
