#!/usr/bin/env bash
# Starts the actual pinned upstream Loom Node in its documented Easy mode.
set -euo pipefail
umask 077
if (( $# < 2 )); then echo 'Usage: with-staging-conference.sh /path/to/0800x/Loom command [args...]' >&2; exit 2; fi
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
node_pid= proxy_pid= livekit_pid= livekit_container=
stop_child() {
  local pid="$1" label="$2" attempt
  [[ -n "$pid" ]] || return 0
  # Only exact child jobs started by this shell; never another listener.
  if jobs -pr | grep -Fxq "$pid"; then kill -TERM "$pid" 2>/dev/null || true; fi
  for attempt in 1 2 3 4 5 6 7 8 9 10; do
    if ! jobs -pr | grep -Fxq "$pid"; then wait "$pid" 2>/dev/null || true; return 0; fi
    sleep 1
  done
  if jobs -pr | grep -Fxq "$pid"; then
    echo "LoomConferenceStage: $label exceeded graceful shutdown; terminating disposable child" >&2
    kill -KILL "$pid" 2>/dev/null || true
  fi
  for attempt in 1 2; do
    if ! jobs -pr | grep -Fxq "$pid"; then wait "$pid" 2>/dev/null || true; return 0; fi
    sleep 1
  done
  echo "LoomConferenceStage: $label cleanup unconfirmed" >&2
  return 1
}
cleanup() {
  result=$?
  trap - EXIT INT TERM
  cleanup_failed=false
  echo "LoomConferenceStage: disposable teardown (exit=$result)" >&2
  stop_child "$proxy_pid" tls-proxy || cleanup_failed=true
  stop_child "$node_pid" node || cleanup_failed=true
  stop_child "$livekit_pid" livekit || cleanup_failed=true
  # This cidfile belongs only to our docker-run invocation. Never remove by
  # guessed name or use unbounded daemon calls; do not dump SFU/Node logs.
  if [[ -s "$tmp/livekit.cid" ]]; then
    cid="$(cat "$tmp/livekit.cid")"
    if [[ "$cid" =~ ^[0-9a-f]{64}$ ]]; then
      if ! timeout --signal=TERM --kill-after=5s 20s docker rm -f "$cid" >/dev/null 2>&1; then
        # --rm may already have removed it. Prove absence using a successful
        # bounded daemon listing, never interpret a daemon failure as absence.
        remaining=
        if ! remaining="$(timeout --signal=TERM --kill-after=5s 8s docker ps -aq --no-trunc --filter "id=$cid" 2>/dev/null)" || [[ -n "$remaining" ]]; then
          cleanup_failed=true; echo 'LoomConferenceStage: owned SFU container cleanup unconfirmed' >&2
        fi
      fi
    else
      cleanup_failed=true
      echo 'LoomConferenceStage: malformed SFU cidfile' >&2
    fi
  elif [[ -n "$livekit_container" ]]; then
    # If docker-run died during creation, no cidfile is not sufficient proof
    # of absence. A successful name-filtered listing must show none.
    remaining=
    if ! remaining="$(timeout --signal=TERM --kill-after=5s 8s docker ps -aq --no-trunc --filter "name=^/${livekit_container}$" 2>/dev/null)" || [[ -n "$remaining" ]]; then
      cleanup_failed=true; echo 'LoomConferenceStage: SFU creation outcome unconfirmed' >&2
    fi
  fi
  # Diagnostics contain only stage/result; raw Node/proxy/SFU logs may
  # contain test account/token material and remain private in temporary files.
  if "$cleanup_failed" && (( result == 0 )); then result=1; fi
  rm -rf -- "$tmp"
  exit "$result"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
origin=https://127.0.0.1:18483
openssl req -x509 -newkey rsa:2048 -sha256 -nodes -days 1 -subj '/CN=127.0.0.1' -addext 'subjectAltName=IP:127.0.0.1' -keyout "$tmp/tls.key" -out "$tmp/tls.crt" >/dev/null 2>&1
keytool -importcert -noprompt -storetype PKCS12 -alias disposable-loom-node -file "$tmp/tls.crt" -keystore "$tmp/trust.p12" -storepass changeit >/dev/null
# Disposable real private SFU API. Explicit binary path/version supplied.

lkkey="test$(openssl rand -hex 8)"
lksecret="$(openssl rand -hex 32)"
printf 'port: 17880\nbind_addresses: ["127.0.0.1"]\nrtc:\n  tcp_port: 17881\n  port_range_start: 17900\n  port_range_end: 17910\n  use_external_ip: false\nkeys:\n  %s: %s\n' "$lkkey" "$lksecret" > "$tmp/livekit.yaml"
if [[ -n "${LIVEKIT_TEST_BIN:-}" ]]; then
  "$LIVEKIT_TEST_BIN" --config "$tmp/livekit.yaml" --node-ip 127.0.0.1 >"$tmp/livekit.log" 2>&1 &
else
  image=livekit/livekit-server:v1.13.9
  timeout --signal=TERM --kill-after=10s 180s docker pull "$image" >/dev/null
  timeout --signal=TERM --kill-after=5s 30s docker run --rm --network none "$image" --version | grep -Fx 'livekit-server version 1.13.9'
  livekit_container="loom-conference-fixture-$(openssl rand -hex 8)"
  docker run --rm --pull never --cidfile "$tmp/livekit.cid" --name "$livekit_container" --network host -v "$tmp/livekit.yaml:/etc/livekit.yaml:ro" "$image" --config /etc/livekit.yaml --node-ip 127.0.0.1 >"$tmp/livekit.log" 2>&1 &
fi
livekit_pid=$!
sfuready=false
for i in $(seq 1 30); do kill -0 "$livekit_pid" || exit 1; if curl --silent --fail --max-time 1 http://127.0.0.1:17880/ >/dev/null; then sfuready=true; break; fi; sleep 1; done
"$sfuready" || { echo 'Disposable SFU not ready' >&2; exit 1; }
# Prevent accidental reuse of the host application's configuration/environment.
(
  cd "$repo/services/loom_server"
  exec env -i PATH="$PATH" HOME="$HOME" \
    LOOM_MODE=easy LOOM_HOST=127.0.0.1 LOOM_PORT=18484 \
    LOOM_CONFIG="$tmp/node.json" LOOM_DATA_DIR="$tmp/data" LOOM_ATTACHMENTS_DIR="$tmp/data/attachments" \
    LOOM_PUBLIC_DOMAIN=127.0.0.1:18483 LOOM_PUBLIC_BASE_URL="$origin" \
    LOOM_REGISTRATION_POLICY=open LOOM_FEDERATION_MODE=disabled LOOM_LAN_DISCOVERY=false LOOM_CALLS_ENABLED=true LOOM_VOICE_CALLS_ENABLED=true LOOM_VIDEO_CALLS_ENABLED=true \
    LOOM_GROUP_CALLS_ENABLED=true LOOM_GROUP_CALLS_API_URL=http://127.0.0.1:17880 LOOM_GROUP_CALLS_API_KEY="$lkkey" LOOM_GROUP_CALLS_API_SECRET="$lksecret" LOOM_GROUP_CALLS_MAX_PARTICIPANTS=8 \
    node --experimental-strip-types src/index.ts
) >"$tmp/node.log" 2>&1 &
node_pid=$!
node "$here/staging-tls-proxy.mjs" "$tmp/tls.key" "$tmp/tls.crt" 18483 18484 >"$tmp/proxy.log" 2>&1 &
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
# Test source configures HTTPS trust in only its own JUnit process; do not modify system trust.
"$@"
