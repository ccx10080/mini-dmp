#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT_DIR"

mkdir -p data

if [ ! -f "target/mini-dmp.jar" ]; then
  echo "[mini-dmp] 正在打包单 JAR（使用阿里云 Maven 镜像）..."
  mvn -s settings-aliyun.xml -U clean package -DskipTests
fi

echo "[mini-dmp] 启动单 JAR 服务（端口 8090，内置 H2 + Quartz + Hazelcast + DuckDB）..."
exec java -Xms512m -Xmx2g -jar target/mini-dmp.jar "$@"
