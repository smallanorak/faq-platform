#!/usr/bin/env bash
# 在 Linux x86_64 上把 Executa 打成 PyInstaller 单文件，并产出 Anna 发布用的 tar.gz。
# 用法：bash anna-app/scripts/build-binary.sh
set -euo pipefail

DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
EXEC_DIR="$DIR/executas/faq-platform-assistant"
NAME="faq-platform-assistant"

VERSION="$(python3 -c 'import json,sys;print(json.load(open(sys.argv[1]))["version"])' "$EXEC_DIR/executa.json")"

cd "$EXEC_DIR"
rm -rf dist build .venv-build
python3 -m venv .venv-build
# shellcheck disable=SC1091
. .venv-build/bin/activate
pip install -q --upgrade pip
pip install -q pyinstaller

pyinstaller --onefile --clean --name "$NAME" faq_platform_assistant_plugin.py >/dev/null

# 协议自检：describe 必须返回一行 JSON
printf '%s\n' '{"jsonrpc":"2.0","id":1,"method":"describe"}' | "./dist/$NAME" | head -c 120
echo

tar czf "dist/$NAME-$VERSION-linux-x86_64.tar.gz" -C dist "$NAME"
ls -lh "dist/$NAME-$VERSION-linux-x86_64.tar.gz"
