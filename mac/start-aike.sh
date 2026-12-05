#!/usr/bin/env bash
set -euo pipefail

here=$(cd "$(dirname "$0")" && pwd)
data="$HOME/.local/share/mini-t-aike"
bind=${AIKE_BIND_IP:-$(ipconfig getifaddr en0 || ipconfig getifaddr en1 || true)}
if [[ -z "$bind" ]]; then
  printf '%s\n' '请设置 AIKE_BIND_IP 为 Mac 的局域网 IPv4 地址。' >&2
  exit 1
fi

model_pid=
stop_model() {
  if [[ -n "$model_pid" ]]; then kill "$model_pid" 2>/dev/null || true; fi
}
trap stop_model EXIT

if [[ -z "${AIKE_CHAT_URL:-}" ]] && ! curl -fsS --max-time 2 http://127.0.0.1:17660/health >/dev/null 2>&1; then
  server=$(command -v llama-server || true)
  if [[ -z "$server" && -d "$data/runtime" ]]; then
    server=$(find "$data/runtime" -type f -name llama-server -print -quit)
  fi
  if [[ -z "$server" ]]; then
    printf '%s\n' '没有找到爱可的 llama-server。' >&2
    exit 1
  fi
  "$server" -m "$data/models/qwen2.5-1.5b-instruct-q4_k_m.gguf" --host 127.0.0.1 --port 17660 \
    -c 1536 --parallel 1 -t 4 > "$data/llama-server.log" 2>&1 &
  model_pid=$!
  for _ in {1..24}; do
    if curl -fsS --max-time 2 http://127.0.0.1:17660/health >/dev/null 2>&1; then break; fi
    if ! kill -0 "$model_pid" 2>/dev/null; then break; fi
    sleep 1
  done
  if ! curl -fsS --max-time 2 http://127.0.0.1:17660/health >/dev/null 2>&1; then
    printf '本地模型未启动。日志 %s\n' "$data/llama-server.log" >&2
    exit 1
  fi
fi

python_bin="$data/realtime-venv/bin/python"
if [[ ! -x "$python_bin" ]]; then python_bin=python3; fi
"$python_bin" "$here/aike_bridge.py" --bind "$bind" --port "${AIKE_BRIDGE_PORT:-18766}"
