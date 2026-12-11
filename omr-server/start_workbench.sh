#!/usr/bin/env bash
set -euo pipefail
DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$DIR"

if [[ ! -d .venv ]]; then
  echo ">>> 首次启动：正在创建 Python 虚拟环境并安装依赖..."
  if command -v uv >/dev/null 2>&1; then
    uv venv --python 3.12 .venv
    uv pip install -r requirements.txt
  else
    python3 -m venv .venv
    ./.venv/bin/pip install -r requirements.txt
  fi
fi

PORT="${PORT:-8765}"
echo "========================================="
echo " 第五人格钢琴 OMR 网页工作台已启动"
echo " 浏览器打开: http://127.0.0.1:${PORT}"
echo "========================================="
exec ./.venv/bin/uvicorn app:app --host 0.0.0.0 --port "$PORT"
