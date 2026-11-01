#!/usr/bin/env bash
# Offline tests for deploy/deploy-vps.sh and deploy/verify-backend-mqtt.sh.
# Fake docker/git/curl on PATH: no daemon, network, SSH or secret is touched.
set -Eeuo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
BIN="$WORK/bin"
mkdir -p "$BIN"
passed=0
failed=0

cat >"$BIN/docker" <<'STUB'
#!/usr/bin/env bash
echo "docker $*" >>"$FAKE_CALLS"
case "$1" in
  inspect)
    case "$3" in
      *State.Running*) echo "$FAKE_RUNNING" ;;
      *State.StartedAt*) echo "$FAKE_STARTED_AT" ;;
      *Config.Image*) echo "$FAKE_IMAGE" ;;
      *ExtraHosts*) printf '%b' "$FAKE_EXTRA_HOSTS" ;;
    esac ;;
  exec)
    shift 2
    case "$1" in
      getent) if [[ -n "$FAKE_RESOLVED" ]]; then echo "$FAKE_RESOLVED      $3"; else exit 2; fi ;;
      cat) cat "$FAKE_TCP" ;;
    esac ;;
  # Only "--since <this run's StartedAt>" hides the logs of earlier runs of the same container.
  logs) if [[ "$2" == --since && "$3" == "$FAKE_STARTED_AT" ]]; then cat "$FAKE_LOG"; else cat "$FAKE_LOG_PREVIOUS" "$FAKE_LOG"; fi ;;
  container) exit "$FAKE_CONTAINER_EXISTS" ;;
esac
exit 0
STUB
cat >"$BIN/git" <<'STUB'
#!/usr/bin/env bash
echo "git $*" >>"$FAKE_CALLS"
case "$1" in
  rev-parse) echo abc1234 ;;
  diff) exit "$FAKE_GIT_DIRTY" ;;
esac
exit 0
STUB
cat >"$BIN/curl" <<'STUB'
#!/usr/bin/env bash
exit "$FAKE_CURL_EXIT"
STUB
# Retry loops must not slow the tests down.
cat >"$BIN/sleep" <<'STUB'
#!/usr/bin/env bash
exit 0
STUB
chmod +x "$BIN/docker" "$BIN/git" "$BIN/curl" "$BIN/sleep"
export PATH="$BIN:$PATH"
export FAKE_CALLS="$WORK/calls" FAKE_TCP="$WORK/tcp" FAKE_LOG="$WORK/log" FAKE_LOG_PREVIOUS="$WORK/log.previous"
export MQTT_VERIFY_TIMEOUT_SECONDS=0 MQTT_VERIFY_INTERVAL_SECONDS=0
touch "$WORK/env"

PIN='hsmibot-vps.tailefcec3.ts.net:100.118.254.28'
TCP_HEADER='  sl  local_address rem_address   st tx_queue rx_queue tr tm->when retrnsmt   uid  timeout inode'
# Remote 100.118.254.28:8883 as the kernel prints it (little-endian hex), IPv4 and IPv4-mapped IPv6.
V4_ESTABLISHED='   0: 0200A8C0:A1B2 1CFE7664:22B3 01 00000000:00000000 00:00000000 00000000   999        0 4242 1'
V6_ESTABLISHED='   0: 0000000000000000FFFF00000200A8C0:A1B2 0000000000000000FFFF00001CFE7664:22B3 01 00000000:00000000 00:00000000 00000000   999        0 4243 1'
V4_SYN_SENT='   0: 0200A8C0:A1B2 1CFE7664:22B3 02 00000000:00000000 00:00000000 00000000   999        0 4244 1'
V4_PUBLIC_IP='   0: 0200A8C0:A1B2 C8513067:22B3 01 00000000:00000000 00:00000000 00000000   999        0 4245 1'
GRANTED='2026-11-01T10:00:01.000Z  INFO 1 --- [MQTT Call: hsmibot-backend] c.h.workflow.mqtt.PahoMqttWire : MQTT command subscriptions granted'
DENIED='2026-11-01T10:00:01.000Z ERROR 1 --- [MQTT Call: hsmibot-backend] c.h.workflow.mqtt.PahoMqttWire : MQTT subscription denied or QoS 1 unavailable'
DISCONNECTED='2026-11-01T10:05:00.000Z  INFO 1 --- [MQTT Disc: hsmibot-backend] c.h.workflow.mqtt.PahoMqttWire : MQTT disconnected (141)'
CONNECT_FAILED='2026-11-01T10:05:05.000Z  WARN 1 --- [scheduling-1] c.h.workflow.mqtt.PahoMqttWire : MQTT connect failed (UnknownHostException)'
EXPECTED_RUN="docker run -d --name hsmibot-be --restart unless-stopped --env-file $WORK/env --add-host=$PIN -p 8080:8080 -v hsmibot_faces:/app/var/private-faces:z -v hsmibot_maps:/app/var/private-maps:z hsmibot-be:abc1234"

healthy() {
  export FAKE_RUNNING=true FAKE_IMAGE=hsmibot-be:abc1234 FAKE_EXTRA_HOSTS="other.example:10.0.0.1\n$PIN\n"
  export FAKE_RESOLVED=100.118.254.28 FAKE_GIT_DIRTY=0 FAKE_CURL_EXIT=0 FAKE_CONTAINER_EXISTS=0
  export FAKE_STARTED_AT=2026-11-01T10:00:00.123456789Z
  printf '%s\n' 'Started BeHsmibotApplication (previous run)' >"$FAKE_LOG_PREVIOUS"
  printf '%s\n%s\n' "$TCP_HEADER" "$V6_ESTABLISHED" >"$FAKE_TCP"
  printf '%s\n%s\n' 'Started BeHsmibotApplication' "$GRANTED" >"$FAKE_LOG"
  : >"$FAKE_CALLS"
}

ok() { passed=$((passed + 1)); echo "ok   $1"; }
bad() { failed=$((failed + 1)); echo "FAIL $1"; sed 's/^/     /' "$WORK/out"; }

# check NAME EXPECTED_EXIT EXPECTED_TEXT COMMAND...
check() {
  local name="$1" expected_exit="$2" expected_text="$3" status=0
  shift 3
  "$@" >"$WORK/out" 2>&1 || status=$?
  if [[ "$status" == "$expected_exit" ]] && grep -Fq -- "$expected_text" "$WORK/out"; then ok "$name"; else
    echo "     exit $status, expected $expected_exit and '$expected_text'" >>"$WORK/out"; bad "$name"; fi
}
calls_have() { if grep -Fxq -- "$2" "$FAKE_CALLS"; then ok "$1"; else cp "$FAKE_CALLS" "$WORK/out"; bad "$1"; fi; }
calls_lack() { if ! grep -Fq -- "$2" "$FAKE_CALLS"; then ok "$1"; else cp "$FAKE_CALLS" "$WORK/out"; bad "$1"; fi; }
file_has() { if grep -Fq -- "$3" "$2"; then ok "$1"; else echo "missing: $3" >"$WORK/out"; bad "$1"; fi; }
file_lacks() { if ! grep -Fq -- "$3" "$2"; then ok "$1"; else echo "unexpected: $3" >"$WORK/out"; bad "$1"; fi; }

verify() { EXPECTED_IMAGE=hsmibot-be:abc1234 bash "$ROOT/deploy/verify-backend-mqtt.sh"; }
deploy() { APP_DIR="$ROOT" ENV_FILE="$WORK/env" DEPLOY_SKIP_PULL="$1" bash "$ROOT/deploy/deploy-vps.sh"; }

# --- verify-backend-mqtt.sh ---
healthy
check "verify: IPv4-mapped IPv6 socket and granted subscriptions pass" 0 "MQTT_HEALTH=PASS" verify
healthy; printf '%s\n%s\n' "$TCP_HEADER" "$V4_ESTABLISHED" >"$FAKE_TCP"
check "verify: plain IPv4 socket passes" 0 "mqtt_tcp=ESTABLISHED 100.118.254.28:8883" verify
healthy; FAKE_RUNNING=false
check "verify: stopped container fails" 1 "MQTT_HEALTH=FAIL CONTAINER=NOT_RUNNING" verify
healthy; FAKE_IMAGE=hsmibot-be:old
check "verify: old image fails" 1 "MQTT_HEALTH=FAIL CONTAINER_IMAGE=MISMATCH" verify
healthy; FAKE_EXTRA_HOSTS="other.example:10.0.0.1\n"
check "verify: missing --add-host fails" 1 "MQTT_HEALTH=FAIL DNS_PIN=MISSING" verify
healthy; FAKE_EXTRA_HOSTS="hsmibot-vps.tailefcec3.ts.net:103.48.81.200\n"
check "verify: pin to the wrong IP fails" 1 "MQTT_HEALTH=FAIL DNS_PIN=MISSING" verify
healthy; FAKE_RESOLVED=103.48.81.200
check "verify: public DNS answer inside the container fails" 1 "resolved to '103.48.81.200'" verify
healthy; FAKE_RESOLVED=
check "verify: unresolvable broker host fails" 1 "MQTT_HEALTH=FAIL DNS_RESOLUTION=WRONG" verify
healthy; printf '%s\n%s\n' "$TCP_HEADER" "$V4_SYN_SENT" >"$FAKE_TCP"
check "verify: connection still in SYN_SENT fails" 1 "MQTT_HEALTH=FAIL MQTT_TCP=NOT_ESTABLISHED" verify
healthy; printf '%s\n%s\n' "$TCP_HEADER" "$V4_PUBLIC_IP" >"$FAKE_TCP"
check "verify: connection to the public IP fails" 1 "MQTT_HEALTH=FAIL MQTT_TCP=NOT_ESTABLISHED" verify
healthy; printf '%s\n' 'Started BeHsmibotApplication' >"$FAKE_LOG"
check "verify: TCP without granted subscriptions fails" 1 "MQTT_HEALTH=FAIL MQTT_SUBSCRIPTION=NOT_GRANTED" verify
healthy; printf '%s\n' "$DENIED" >"$FAKE_LOG"
check "verify: denied subscriptions fail" 1 "MQTT_HEALTH=FAIL MQTT_SUBSCRIPTION=DENIED" verify
healthy; printf '%s\n%s\n' "$DENIED" "$GRANTED" >"$FAKE_LOG"
check "verify: a later reconnect that is granted passes" 0 "MQTT_HEALTH=PASS" verify
healthy; printf '%s\n' "$GRANTED" >"$FAKE_LOG_PREVIOUS"; printf '%s\n' 'Started BeHsmibotApplication' >"$FAKE_LOG"
check "verify: a granted line from an earlier run of the container is ignored" 1 "MQTT_HEALTH=FAIL MQTT_SUBSCRIPTION=NOT_GRANTED" verify
calls_have "verify: logs are read from this run's StartedAt only" "docker logs --since 2026-11-01T10:00:00.123456789Z hsmibot-be"
healthy; printf '%s\n%s\n' "$GRANTED" "$DISCONNECTED" >"$FAKE_LOG"
check "verify: granted then disconnected fails" 1 "MQTT_HEALTH=FAIL MQTT_SUBSCRIPTION=DISCONNECTED" verify
healthy; printf '%s\n%s\n%s\n' "$GRANTED" "$DISCONNECTED" "$CONNECT_FAILED" >"$FAKE_LOG"
check "verify: granted then a failing reconnect fails" 1 "MQTT_HEALTH=FAIL MQTT_SUBSCRIPTION=NOT_GRANTED" verify
healthy; printf '%s\n%s\n%s\n' "$GRANTED" "$DISCONNECTED" "$GRANTED" >"$FAKE_LOG"
check "verify: granted again after a reconnect passes" 0 "MQTT_HEALTH=PASS" verify
healthy
check "verify: invalid broker IP is rejected" 1 "MQTT_HEALTH=FAIL CONFIG=INVALID" env MQTT_BROKER_IP=not-an-ip bash "$ROOT/deploy/verify-backend-mqtt.sh"

# --- deploy-vps.sh ---
healthy
check "deploy: healthy MQTT deploys" 0 "Backend deployed: hsmibot-be:abc1234" deploy 1
calls_have "deploy: docker run keeps every option and adds the DNS pin" "$EXPECTED_RUN"
calls_have "deploy: old container is replaced" "docker rm -f hsmibot-be"
calls_have "deploy: MQTT verification runs inside the new container" "docker exec hsmibot-be getent hosts hsmibot-vps.tailefcec3.ts.net"
healthy; printf '%s\n%s\n' "$TCP_HEADER" "$V4_SYN_SENT" >"$FAKE_TCP"
check "deploy: MQTT failure fails the deployment" 1 "MQTT_HEALTH=FAIL MQTT_TCP=NOT_ESTABLISHED" deploy 1
file_lacks "deploy: no success line after an MQTT failure" "$WORK/out" "Backend deployed:"
healthy; FAKE_CURL_EXIT=7
check "deploy: HTTP never ready fails before the MQTT check" 1 "Backend did not become ready" deploy 1
calls_lack "deploy: no MQTT check when HTTP never became ready" "getent hosts"
healthy; FAKE_GIT_DIRTY=1
check "deploy: hand-edited VPS checkout is refused" 1 "Refusing to deploy" deploy 0
calls_lack "deploy: refused checkout builds nothing" "docker build"
healthy; rm -f "$WORK/env"
check "deploy: missing env file fails" 1 "Missing environment file" deploy 1
touch "$WORK/env"

# --- workflow triggers (static) ---
DEPLOY_YML="$ROOT/.github/workflows/deploy-vps.yml"
CI_YML="$ROOT/.github/workflows/ci.yml"
file_has "workflow: deploy runs on closed pull requests into main" "$DEPLOY_YML" "types: [closed]"
file_has "workflow: deploy only when the pull request was merged" "$DEPLOY_YML" "github.event.pull_request.merged == true"
file_has "workflow: deploys are serialized" "$DEPLOY_YML" "cancel-in-progress: false"
file_lacks "workflow: deploy has no push trigger (no duplicate deploy)" "$DEPLOY_YML" "push:"
file_has "workflow: deploy runs the Git-managed script" "$DEPLOY_YML" "bash deploy/deploy-vps.sh"
file_has "workflow: CI builds and tests pull requests" "$CI_YML" "./mvnw -B test"
file_lacks "workflow: CI never runs on merge/close" "$CI_YML" "closed"
file_lacks "workflow: CI uses no deployment secrets" "$CI_YML" "secrets."

echo "passed=$passed failed=$failed"
[[ "$failed" == 0 ]]
