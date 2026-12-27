#!/usr/bin/env bash
# Starts the actual pinned upstream Loom Node in its documented Easy mode.
set -euo pipefail
umask 077
if (( $# < 2 )); then echo 'Usage: with-staging-call-node.sh /path/to/0800x/Loom command [args...]' >&2; exit 2; fi
repo="$(cd "$1" && pwd)"
shift
pin="$(git -C "$repo" rev-parse HEAD)"
case "$pin" in
  f8e6fe326bc33d8ec6da04e8b7a6225cd6849825|0cc390fb33183b5c303e112efc2277dc07cd3a54) ;;
  *) echo 'Unexpected Loom server revision' >&2; exit 2 ;;
esac
# Refuse to run modified backend source, keeping the integration claim reproducible.
git -C "$repo" diff --quiet "$pin" -- services/loom_server || { echo 'Modified Loom server source' >&2; exit 2; }
here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
tmp="$(mktemp -d)"
node_pid= proxy_pid=
stop_child() {
  local pid="$1" label="$2" attempt
  [[ -n "$pid" ]] || return 0
  # Only these exact runner-created child jobs, never another listening process.
  if jobs -pr | grep -Fxq "$pid"; then kill -TERM "$pid" 2>/dev/null || true; fi
  for attempt in 1 2 3 4 5 6 7 8 9 10; do
    if ! jobs -pr | grep -Fxq "$pid"; then wait "$pid" 2>/dev/null || true; return 0; fi
    sleep 1
  done
  if jobs -pr | grep -Fxq "$pid"; then
    echo "LoomShellStage: $label graceful shutdown exceeded 10s; terminating disposable child" >&2
    kill -KILL "$pid" 2>/dev/null || true
  fi
  wait "$pid" 2>/dev/null || true
}
cleanup() {
  result=$?
  trap - EXIT INT TERM
  echo "LoomShellStage: disposable Node teardown (exit=$result)" >&2
  stop_child "$proxy_pid" tls-proxy
  stop_child "$node_pid" node
  # Only bootstrap diagnostics, never the temporary DB or private keys.
  if (( result != 0 )); then echo 'Disposable Node bootstrap diagnostics:' >&2; if [[ -f "$tmp/bootstrap.log" ]]; then cat "$tmp/bootstrap.log" >&2; else tail -n 40 "$tmp/node.log" "$tmp/proxy.log" 2>/dev/null >&2 || true; fi; fi
  rm -rf -- "$tmp"
  exit "$result"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
origin=https://127.0.0.1:17483
openssl req -x509 -newkey rsa:2048 -sha256 -nodes -days 1 -subj '/CN=127.0.0.1' -addext 'subjectAltName=IP:127.0.0.1' -keyout "$tmp/tls.key" -out "$tmp/tls.crt" >/dev/null 2>&1
keytool -importcert -noprompt -storetype PKCS12 -alias disposable-loom-node -file "$tmp/tls.crt" -keystore "$tmp/trust.p12" -storepass changeit >/dev/null
# Prevent accidental reuse of the host application's configuration/environment.
(
  cd "$repo/services/loom_server"
  exec env -i PATH="$PATH" HOME="$HOME" \
    LOOM_MODE=easy LOOM_HOST=127.0.0.1 LOOM_PORT=17484 \
    LOOM_CONFIG="$tmp/node.json" LOOM_DATA_DIR="$tmp/data" LOOM_ATTACHMENTS_DIR="$tmp/data/attachments" \
    LOOM_PUBLIC_DOMAIN=127.0.0.1:17483 LOOM_PUBLIC_BASE_URL="$origin" \
    LOOM_REGISTRATION_POLICY=open LOOM_FEDERATION_MODE=disabled LOOM_LAN_DISCOVERY=false LOOM_CALLS_ENABLED=true LOOM_VOICE_CALLS_ENABLED=true LOOM_VIDEO_CALLS_ENABLED=false \
    LOOM_STUN_URLS=stun:127.0.0.1:3478 LOOM_TURN_URLS=turn:127.0.0.1:3478?transport=udp,turns:127.0.0.1:5349?transport=tcp \
    LOOM_TURN_SHARED_SECRET="$(openssl rand -hex 32)" LOOM_RTC_CREDENTIAL_TTL_SECONDS=600 \
    node --experimental-strip-types src/index.ts
) >"$tmp/node.log" 2>&1 &
node_pid=$!
node "$here/staging-call-tls-proxy.mjs" "$tmp/tls.key" "$tmp/tls.crt" 17483 17484 >"$tmp/proxy.log" 2>&1 &
proxy_pid=$!
ready=false
for attempt in $(seq 1 60); do
  kill -0 "$node_pid" && kill -0 "$proxy_pid" || exit 1
  if curl --silent --fail --max-time 2 --cacert "$tmp/tls.crt" "$origin/readyz" >/dev/null; then ready=true; break; fi
  sleep 1
done
"$ready" || { echo 'Disposable Node did not become ready' >&2; exit 1; }
# Check exact advertised identity endpoint rather than silently testing another process.
curl --silent --fail --max-time 3 --cacert "$tmp/tls.crt" "$origin/.well-known/loom/server" | node -e "let s='';process.stdin.on('data',d=>s+=d);process.stdin.on('end',()=>{let d=JSON.parse(s);if(d.endpoint!=='$origin'||d.protocol!=='loom-federation-v1')process.exit(1)})"
export LOOM_TEST_NODE_URL="$origin"
export LOOM_TEST_NODE_CA="$tmp/tls.crt"
export LOOM_TEST_NODE_TRUSTSTORE="$tmp/trust.p12"
# Snapshot startup diagnostics BEFORE any disposable enrollment/traffic; no post-request logs.
head -n 40 "$tmp/node.log" "$tmp/proxy.log" > "$tmp/bootstrap.log" 2>/dev/null || true
echo "LoomShellStage: disposable Node ready; entering test command"
# Test source configures HTTPS trust in only its own JUnit process; do not modify system trust.
"$@"
