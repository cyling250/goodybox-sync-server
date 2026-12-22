<#
.SYNOPSIS
    一键平滑滚动热部署 goodybox-sync-server 到自建 Linux 主机（支持环境变量 GOODYBOX_SERVER_HOST）。
    打包 fat jar -> 上传至 releases/ -> 原子切换 current.jar -> 重启服务 -> 本机健康探活（失败自动回滚）。
    示例：
      .\scripts\deploy-server.ps1 -ServerHost root@<YOUR_SERVER_IP>
#>
param(
    [string]$ServerHost = $(if ($env:GOODYBOX_SERVER_HOST) { $env:GOODYBOX_SERVER_HOST } else { "root@<YOUR_SERVER_IP>" }),
    [string]$JavaHome = $(if ($env:JAVA_HOME) { $env:JAVA_HOME } else { "<PATH_TO_JDK_21>" }),
    [string]$RemoteRoot = "/opt/goodybox-sync",
    [int]$HealthPort = $(if ($env:GOODYBOX_HEALTH_PORT) { [int]$env:GOODYBOX_HEALTH_PORT } else { 8444 })
)

if ($ServerHost -like "*<YOUR_SERVER_IP>*") {
    throw "请通过 -ServerHost 或环境变量 GOODYBOX_SERVER_HOST 指定真实服务器地址（如 root@203.0.113.10）"
}

$ErrorActionPreference = "Stop"
$RepoRoot = Split-Path -Parent $PSScriptRoot
$env:JAVA_HOME = $JavaHome

Write-Host "==> 1/4 本地构建 fat jar (JDK 21)" -ForegroundColor Cyan
Push-Location $RepoRoot
try {
    mvn package -DskipTests
    if ($LASTEXITCODE -ne 0) { throw "mvn package 失败" }
} finally {
    Pop-Location
}

$Jar = Get-ChildItem (Join-Path $RepoRoot "target\goodybox-sync-server-*.jar") |
    Where-Object { $_.Name -notlike "*.original" } |
    Sort-Object LastWriteTime -Descending |
    Select-Object -First 1
if (-not $Jar) { throw "未找到构建产物 target/goodybox-sync-server-*.jar" }

$Stamp = Get-Date -Format "yyyyMMdd_HHmmss"
$RemoteJar = "$RemoteRoot/releases/goodybox-sync-server-$Stamp.jar"

Write-Host "==> 2/4 上传 $($Jar.Name) -> ${ServerHost}:$RemoteJar" -ForegroundColor Cyan
ssh $ServerHost "mkdir -p $RemoteRoot/releases"
scp $Jar.FullName "${ServerHost}:$RemoteJar"
if ($LASTEXITCODE -ne 0) { throw "scp 上传失败" }

Write-Host "==> 3/4 原子切换软链并滚动重启（失败自动回滚）" -ForegroundColor Cyan
$RemoteScript = @"
set -euo pipefail
chown goodybox:goodybox "$RemoteJar"
chmod 640 "$RemoteJar"
PREV=""
if [ -L "$RemoteRoot/current.jar" ]; then
  PREV=`$(readlink -f "$RemoteRoot/current.jar")
fi
ln -sfn "$RemoteJar" "$RemoteRoot/current.jar"
systemctl restart goodybox-sync
for i in `$(seq 1 25); do
  if curl -fsS "http://127.0.0.1:$HealthPort/actuator/health" 2>/dev/null | grep -q '"UP"'; then
    echo "HEALTH_OK: $RemoteJar"
    # 仅保留最近 5 个版本防占满磁盘
    ls -1t "$RemoteRoot"/releases/goodybox-sync-server-*.jar | tail -n +6 | xargs -r rm -f
    exit 0
  fi
  sleep 1
done
echo "HEALTH_FAILED -> 回滚到旧版本: `$PREV" >&2
if [ -n "`$PREV" ] && [ -f "`$PREV" ]; then
  ln -sfn "`$PREV" "$RemoteRoot/current.jar"
  systemctl restart goodybox-sync
fi
exit 1
"@

$RemoteScript | ssh $ServerHost "tr -d '\r' | bash -s"
if ($LASTEXITCODE -ne 0) { throw "远程部署失败，已触发回滚" }

Write-Host "==> 4/4 部署完成且健康探活通过！" -ForegroundColor Green
