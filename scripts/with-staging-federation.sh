#!/usr/bin/env bash
# Genuine pinned original Loom Nodes, two isolated HTTPS loopback origins with explicit mutual trust.
# Original trusted-only policy rejects private addresses; original hybrid mode intentionally permits
# private lab addresses, while both peers are explicitly trusted using original admin endpoint.
set -euo pipefail
umask 077
if (( $# < 2 )); then echo 'Usage: with-staging-federation.sh /path/to/0800x/Loom command [args...]' >&2; exit 2; fi
repo="$(cd "$1" && pwd)";shift
case "$(git -C "$repo" rev-parse HEAD)" in 0cc390fb33183b5c303e112efc2277dc07cd3a54|f8e6fe326bc33d8ec6da04e8b7a6225cd6849825) ;; *) echo 'Unexpected Loom server pin' >&2; exit 2;; esac
git -C "$repo" diff --quiet HEAD -- services/loom_server || { echo 'Modified Loom server source' >&2;exit 2; }
here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)";tmp="$(mktemp -d)";a_pid= b_pid= a_proxy= b_proxy=
phase=bootstrap
# Only registered direct children of this shell may be signalled. Never call
# potentially blocking wait while the shell still reports an active/stopped job.
owned_active(){ local p="$1" job; while IFS= read -r job; do [[ "$job" == "$p" ]] && return 0; done < <(jobs -pr; jobs -ps); return 1; }
stop_child(){
  local p="$1" label="$2" i
  [[ -n "$p" ]] || return 0
  if owned_active "$p"; then
    kill -TERM "$p" 2>/dev/null || true
    for ((i=0;i<100;i++)); do owned_active "$p" || break; sleep 0.1; done
  fi
  if owned_active "$p"; then
    kill -KILL "$p" 2>/dev/null || true
    for ((i=0;i<20;i++)); do owned_active "$p" || break; sleep 0.1; done
  fi
  if owned_active "$p"; then printf 'Disposable child did not stop: %s\n' "$label" >&2; return 1; fi
  # The job is no longer active/stopped. Reap its already-final exit status;
  # SIGTERM or SIGKILL exit codes are expected, not a harness failure.
  wait "$p" 2>/dev/null || true
  return 0
}
cleanup(){
  local result=$? stopped=true
  trap - EXIT INT TERM
  stop_child "$a_pid" node-a || stopped=false
  stop_child "$b_pid" node-b || stopped=false
  stop_child "$a_proxy" proxy-a || stopped=false
  stop_child "$b_proxy" proxy-b || stopped=false
  if [[ "$stopped" != true ]]; then
    printf 'Disposable federation fixture retained privately: child stop unconfirmed; refusing to remove active data.\n' >&2
    result=1
  else
    rm -rf -- "$tmp"
  fi
  if ((result)); then printf 'Disposable federation test failed in phase %s (status %d); raw Node/proxy logs suppressed.\n' "$phase" "$result" >&2; fi
  exit "$result"
}
trap cleanup EXIT;trap 'exit 130' INT;trap 'exit 143' TERM
origin_a=https://127.0.0.1:17483;origin_b=https://127.0.0.1:17583;admin_a="$(openssl rand -hex 32)";admin_b="$(openssl rand -hex 32)"
openssl req -x509 -newkey rsa:2048 -sha256 -nodes -days 1 -subj '/CN=127.0.0.1' -addext 'subjectAltName=IP:127.0.0.1' -addext 'basicConstraints=critical,CA:TRUE' -keyout "$tmp/tls.key" -out "$tmp/tls.crt" >/dev/null 2>&1
keytool -importcert -noprompt -storetype PKCS12 -alias disposable-federation-ca -file "$tmp/tls.crt" -keystore "$tmp/trust.p12" -storepass changeit >/dev/null
start_node(){ local label="$1" backend="$2" frontend="$3" admin="$4";(
  cd "$repo/services/loom_server"
  exec env -i PATH="$PATH" HOME="$HOME" NODE_EXTRA_CA_CERTS="$tmp/tls.crt" \
    LOOM_MODE=easy LOOM_HOST=127.0.0.1 LOOM_PORT="$backend" LOOM_CONFIG="$tmp/$label.json" LOOM_DATA_DIR="$tmp/$label" LOOM_ATTACHMENTS_DIR="$tmp/$label/attachments" \
    LOOM_PUBLIC_DOMAIN="127.0.0.1:$frontend" LOOM_PUBLIC_BASE_URL="https://127.0.0.1:$frontend" LOOM_ADMIN_TOKEN="$admin" \
    LOOM_REGISTRATION_POLICY=open LOOM_FEDERATION_MODE=hybrid LOOM_LAN_DISCOVERY=false LOOM_CALLS_ENABLED=false node --experimental-strip-types src/index.ts
) >"$tmp/$label.log" 2>&1 & if [[ "$label" == a ]];then a_pid=$!;else b_pid=$!;fi;}
start_node a 17484 17483 "$admin_a";start_node b 17584 17583 "$admin_b"
node "$here/staging-federation-tls-proxy.mjs" "$tmp/tls.key" "$tmp/tls.crt" 17483 17484 >"$tmp/a-proxy.log" 2>&1 & a_proxy=$!
node "$here/staging-federation-tls-proxy.mjs" "$tmp/tls.key" "$tmp/tls.crt" 17583 17584 >"$tmp/b-proxy.log" 2>&1 & b_proxy=$!
for origin in "$origin_a" "$origin_b";do ready=false;for n in $(seq 1 60);do if curl --silent --fail --max-time 2 --cacert "$tmp/tls.crt" "$origin/readyz" >/dev/null;then ready=true;break;fi;kill -0 "$a_pid" "$b_pid" "$a_proxy" "$b_proxy"||exit 1;sleep 1;done;"$ready"||exit 1;done
api(){ local origin="$1" admin="$2" method="$3" path="$4" body="${5:-}";if [[ -n "$body" ]];then curl --silent --show-error --fail --max-time 15 --cacert "$tmp/tls.crt" -X "$method" -H "Authorization: Bearer $admin" -H 'Content-Type: application/json' --data "$body" "$origin$path";else curl --silent --show-error --fail --max-time 15 --cacert "$tmp/tls.crt" -X "$method" -H "Authorization: Bearer $admin" "$origin$path";fi;}
for pair in a b;do if [[ "$pair" == a ]];then ours="$origin_a" theirs="$origin_b" admin="$admin_a";else ours="$origin_b" theirs="$origin_a" admin="$admin_b";fi
  result="$(api "$ours" "$admin" POST /admin/v1/federation/nodes "{\"domain\":\"${theirs#https://}\"}")"
  id="$(node -e 'const p=JSON.parse(process.argv[1]);if(!/^node:[A-Za-z0-9_-]{43}$/.test(p.nodeId)||p.domain!==process.argv[2]||p.endpoint!=="https://"+process.argv[2])process.exit(1);process.stdout.write(p.nodeId)' "$result" "${theirs#https://}")"
  encoded="$(node -e 'process.stdout.write(encodeURIComponent(process.argv[1]))' "$id")";result="$(api "$ours" "$admin" POST "/admin/v1/federation/nodes/$encoded/trust")";node -e 'const p=JSON.parse(process.argv[1]);if(p.trustState!=="trusted"||p.nodeId!==process.argv[2])process.exit(1)' "$result" "$id"
done
export LOOM_TEST_FEDERATION_A="$origin_a" LOOM_TEST_FEDERATION_B="$origin_b" LOOM_TEST_NODE_TRUSTSTORE="$tmp/trust.p12" LOOM_TEST_FEDERATION_ADMIN_A="$admin_a" LOOM_TEST_FEDERATION_ADMIN_B="$admin_b"
export LOOM_TEST_FEDERATION_CASE_FILE="$tmp/peer-pins.json" LOOM_TEST_FEDERATION_PHASE=baseline
phase=baseline
timeout --kill-after=5s 240s "$@"
test -s "$LOOM_TEST_FEDERATION_CASE_FILE"
# Hostile node-key replacement in only the disposable B data directory, retain actual account
# data and original source. A's old trusted node/domain must refuse automatic replacement.
old_id="$(node -e 'process.stdout.write(JSON.parse(require("fs").readFileSync(process.argv[1],"utf8")).oldNode)' "$LOOM_TEST_FEDERATION_CASE_FILE")"
old_encoded="$(node -e 'process.stdout.write(encodeURIComponent(process.argv[1]))' "$old_id")"
restart_b(){ start_node b 17584 17583 "$admin_b";local ready=false;for n in $(seq 1 60);do if curl --silent --fail --max-time 2 --cacert "$tmp/tls.crt" "$origin_b/readyz" >/dev/null;then ready=true;break;fi;kill -0 "$b_pid"||exit 1;sleep 1;done;"$ready"||exit 1; }
phase=rotate-stop
stop_child "$b_pid" node-b || exit 1;b_pid="";test -s "$tmp/b/node-identity.json";mv "$tmp/b/node-identity.json" "$tmp/disposable-b-previous-identity.json";restart_b
if api "$origin_a" "$admin_a" POST /admin/v1/federation/nodes "{\"domain\":\"${origin_b#https://}\"}" >/dev/null 2>&1;then echo 'Existing original trust unexpectedly accepted automatic remote node replacement' >&2;exit 1;fi
echo 'ORIGINAL_TRUST_REGISTRY_AUTOMATIC_NODE_CHANGE_REJECTED'
# Simulate explicit test operator re-trusting a replacement Node: native user pin STILL must fail.
api "$origin_a" "$admin_a" DELETE "/admin/v1/federation/nodes/$old_encoded" >/dev/null
result="$(api "$origin_a" "$admin_a" POST /admin/v1/federation/nodes "{\"domain\":\"${origin_b#https://}\"}")"
new_id="$(node -e 'const p=JSON.parse(process.argv[1]);if(!/^node:[A-Za-z0-9_-]{43}$/.test(p.nodeId)||p.nodeId===process.argv[2])process.exit(1);process.stdout.write(p.nodeId)' "$result" "$old_id")"
new_encoded="$(node -e 'process.stdout.write(encodeURIComponent(process.argv[1]))' "$new_id")";result="$(api "$origin_a" "$admin_a" POST "/admin/v1/federation/nodes/$new_encoded/trust")";node -e 'const p=JSON.parse(process.argv[1]);if(p.trustState!=="trusted"||p.nodeId!==process.argv[2])process.exit(1)' "$result" "$new_id"
export LOOM_TEST_FEDERATION_PHASE=rotated
phase=rotated
timeout --kill-after=5s 240s "$@"
# Emulate address reassignment by malicious/compromised remote operator at the SAME trusted
# remote node key. Swap two genuine fixture usernames only in the stopped disposable SQLite DB;
# original server code remains unmodified and now signs the replacement valid identity/bundles.
phase=identity-stop
stop_child "$b_pid" node-b || exit 1;b_pid=""
python3 - "$tmp/b/loom.sqlite3" "$LOOM_TEST_FEDERATION_CASE_FILE" <<'PYFIXTURE'
import json,sqlite3,sys,uuid
from pathlib import Path
path=Path(sys.argv[1]);fixture=json.loads(Path(sys.argv[2]).read_text());assert path.is_file() and path.parent.name=='b'
with sqlite3.connect(path) as db:
    db.execute('PRAGMA foreign_keys=ON')
    carol,dave=fixture['carolUsername'],fixture['daveUsername']
    assert db.execute('SELECT identity_id FROM accounts WHERE username=?',(carol,)).fetchone()==(fixture['carolIdentity'],)
    assert db.execute('SELECT identity_id FROM accounts WHERE username=?',(dave,)).fetchone()==(fixture['daveIdentity'],)
    assert db.execute('UPDATE accounts SET username=? WHERE username=?',('fixture_retired_'+uuid.uuid4().hex[:12],carol)).rowcount==1
    assert db.execute('UPDATE accounts SET username=? WHERE username=?',(carol,dave)).rowcount==1
PYFIXTURE
restart_b
export LOOM_TEST_FEDERATION_PHASE=identity
phase=identity
timeout --kill-after=5s 240s "$@"
