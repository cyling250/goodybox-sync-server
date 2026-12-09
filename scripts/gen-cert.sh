#!/usr/bin/env bash
# ============================================================
# 自建 CA（10 年）签发服务器证书（1 年，CN/SAN=服务器 IP）——协议 §6。
# 用法（部署机上）：
#   ./gen-cert.sh 123.45.67.89        # 服务器公网 IP
# 产出 certs/ca.crt（钉进两端客户端）与 certs/server.{crt,key}（服务端挂载）。
# 续签服务器证书：重跑本脚本即可，CA 不动则客户端无需发版。
# ============================================================
set -euo pipefail

SERVER_IP="${1:?用法: gen-cert.sh <服务器IP>}"
OUT_DIR="$(cd "$(dirname "$0")/.." && pwd)/certs"
mkdir -p "$OUT_DIR"
cd "$OUT_DIR"

echo "==> 1/4 自建 CA（10 年）"
openssl genrsa -out ca.key 4096
openssl req -x509 -new -nodes -key ca.key -sha256 -days 3650 \
  -subj "/CN=GoodyBox Sync CA" -out ca.crt

echo "==> 2/4 服务器私钥与 CSR（CN=服务器 IP）"
openssl genrsa -out server.key 2048
openssl req -new -key server.key \
  -subj "/CN=${SERVER_IP}" -out server.csr

echo "==> 3/4 SAN 签发服务器证书（1 年，续签只重跑 2/4~3/4）"
cat > server.ext <<EOF
authorityKeyIdentifier=keyid,issuer
basicConstraints=CA:FALSE
keyUsage = digitalSignature, keyEncipherment
extendedKeyUsage = serverAuth
subjectAltName = IP:${SERVER_IP}
EOF
openssl x509 -req -in server.csr -CA ca.crt -CAkey ca.key -CAcreateserial \
  -out server.crt -days 365 -sha256 -extfile server.ext

echo "==> 4/4 完成："
echo "    服务端挂载：certs/server.crt  certs/server.key（GOODYBOX_SYNC_TLS_CERT/KEY）"
echo "    客户端钉扎：certs/ca.crt（桌面端设置页 CA 路径 / 移动端 network security config）"
openssl x509 -in server.crt -noout -subject -dates
