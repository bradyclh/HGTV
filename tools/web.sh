#!/usr/bin/env bash
# 在 Mac 上啟動紅果TV 網頁版並用預設瀏覽器打開。
# 用法：tools/web.sh [--restart] [--no-open] [--port 8686] [--host 0.0.0.0] [--token <x-tt-token>]
#                    [--access-team <團隊名> --access-aud <AUD tag>]   # Cloudflare Access，見 docs/CLOUDFLARE.md
#   --restart：先停掉同一個埠上正在跑的舊版網頁服務（只停本服務，別的程式占用就中止），再用最新程式啟動。
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
if [[ -z "${JAVA_HOME:-}" && -d /opt/homebrew/opt/openjdk@17 ]]; then
  export JAVA_HOME=/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home
fi
open_flag=(--open)
restart=0
port=8686
args=()
prev=""
for arg in "$@"; do
  if [[ "$arg" == "--no-open" ]]; then open_flag=()
  elif [[ "$arg" == "--restart" ]]; then restart=1
  else
    args+=("$arg")
    [[ "$prev" == "--port" ]] && port="$arg"
  fi
  prev="$arg"
done
# 先建好新版再停舊的：建置失敗時舊服務照常跑。
"$root/android/gradlew" -q -p "$root/android" :web:installDist
if (( restart )); then
  for pid in $(lsof -nP -t -iTCP:"$port" -sTCP:LISTEN 2>/dev/null || true); do
    if ps -o command= -p "$pid" | grep -q "com.hgtv.star.web.WebServerKt"; then
      echo "停止舊的網頁服務（PID $pid，埠 $port）"
      kill "$pid"
      for _ in $(seq 1 50); do kill -0 "$pid" 2>/dev/null || break; sleep 0.2; done
      kill -0 "$pid" 2>/dev/null && { echo "PID $pid 沒有結束，強制停止"; kill -9 "$pid"; }
    else
      echo "埠 $port 被其他程式占用（PID $pid），不是紅果TV 網頁服務，中止。" >&2
      exit 1
    fi
  done
fi
# 讓服務知道原始碼在哪：/api/version 用它判斷「跑著的版本是否落後」。
export HGTV_SOURCE_DIR="$root"
# ${x[@]+...}：macOS 內建 bash 3.2 在 set -u 下展開空陣列會報錯。
exec "$root/android/web/build/install/web/bin/web" ${open_flag[@]+"${open_flag[@]}"} ${args[@]+"${args[@]}"}
