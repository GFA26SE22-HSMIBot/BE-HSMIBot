#!/usr/bin/env bash
set -Eeuo pipefail

# Post-deploy proof that the Backend container really reaches the MQTT broker.
# A running container or an HTTP 200 is not evidence of an MQTT session, so this checks:
#   1. the container runs the expected image,
#   2. Docker pins the broker hostname (ExtraHosts) to its Tailscale IP,
#   3. the hostname resolves to that IP inside the container,
#   4. the container holds an ESTABLISHED TCP connection to IP:port,
#   5. the Backend's latest MQTT state line in the current container run is "subscriptions granted"
#      (logs from earlier runs/restarts are excluded; a later disconnect or denial overrides it).
# It reads no environment file or credential. Exit 0 only when every check passes.

CONTAINER_NAME="${CONTAINER_NAME:-hsmibot-be}"
EXPECTED_IMAGE="${EXPECTED_IMAGE:-}"
# Defaults come from the one reviewed pin file next to this script (read, never sourced).
PIN_FILE="$(dirname "${BASH_SOURCE[0]}")/mqtt-broker.conf"
pin_value() { { sed -n "s/^$1=//p" "$PIN_FILE" 2>/dev/null || true; } | tail -n 1; }
MQTT_BROKER_HOST="${MQTT_BROKER_HOST:-$(pin_value MQTT_BROKER_HOST)}"
MQTT_BROKER_IP="${MQTT_BROKER_IP:-$(pin_value MQTT_BROKER_IP)}"
MQTT_BROKER_PORT="${MQTT_BROKER_PORT:-$(pin_value MQTT_BROKER_PORT)}"
VERIFY_TIMEOUT_SECONDS="${MQTT_VERIFY_TIMEOUT_SECONDS:-120}"
VERIFY_INTERVAL_SECONDS="${MQTT_VERIFY_INTERVAL_SECONDS:-3}"

# Logged by PahoMqttWire only after the broker's SUBACK grants QoS 1 for commands/results.
SUBSCRIBED_LOG='MQTT command subscriptions granted'
# Every PahoMqttWire line that changes the session state; the last one decides.
MQTT_STATE_LINES='MQTT command subscriptions granted|MQTT disconnected \(|MQTT subscription (denied|failed|deferred)|MQTT connect failed'

say() { echo "MQTT_HEALTH $*"; }

fail() {
  echo "MQTT_HEALTH=FAIL $1" >&2
  shift
  for line in "$@"; do echo "  $line" >&2; done
  # Do not echo arbitrary exception text: a broker may reflect a credential in it.
  echo "  Recent Backend MQTT states (details omitted):" >&2
  { docker logs --tail 400 "$CONTAINER_NAME" 2>&1 || true; } | awk '
    /MQTT command subscriptions granted/ { print "    subscriptions granted"; next }
    /MQTT disconnected/ { print "    disconnected"; next }
    /MQTT subscription (denied|failed|deferred)/ { print "    subscription not granted"; next }
    /MQTT connect failed/ { print "    connect/authentication failed" }
  ' | tail -n 10 >&2 || true
  exit 1
}

if [[ ! "$MQTT_BROKER_HOST" =~ ^[A-Za-z0-9.-]+$ ]] || [[ ! "$MQTT_BROKER_IP" =~ ^([0-9]{1,3}\.){3}[0-9]{1,3}$ ]] \
    || [[ ! "$MQTT_BROKER_PORT" =~ ^[0-9]+$ ]]; then
  fail CONFIG=INVALID "MQTT_BROKER_HOST must be a host name, MQTT_BROKER_IP an IPv4 address and MQTT_BROKER_PORT a number" \
    "(defaults: $PIN_FILE)."
fi

# /proc/net/tcp prints IPv4 as little-endian hex; Java's dual-stack sockets show up in
# /proc/net/tcp6 as the IPv4-mapped address ::ffff:a.b.c.d.
IFS=. read -r ip1 ip2 ip3 ip4 <<<"$MQTT_BROKER_IP"
REMOTE_HEX="$(printf '%02X%02X%02X%02X:%04X' "$ip4" "$ip3" "$ip2" "$ip1" "$MQTT_BROKER_PORT")"
REMOTE_HEX6="0000000000000000FFFF0000${REMOTE_HEX}"

running() { [[ "$(docker inspect -f '{{.State.Running}}' "$CONTAINER_NAME" 2>/dev/null)" == "true" ]]; }

# The latest session state since this container run started. StartedAt changes on every
# restart, so a "granted" line from a previous run or session can never satisfy the check.
mqtt_state() {
  local started last
  started="$(docker inspect -f '{{.State.StartedAt}}' "$CONTAINER_NAME" 2>/dev/null || true)"
  [[ -n "$started" ]] || { echo NOT_GRANTED; return; }
  last="$({ docker logs --since "$started" "$CONTAINER_NAME" 2>&1 || true; } | grep -E "$MQTT_STATE_LINES" | tail -n 1 || true)"
  case "$last" in
    *"$SUBSCRIBED_LOG"*) echo GRANTED ;;
    *"MQTT subscription denied"*) echo DENIED ;;
    *"MQTT disconnected"*) echo DISCONNECTED ;;
    *) echo NOT_GRANTED ;;
  esac
}

tcp_established() {
  # A missing tcp6 table must not turn a found IPv4 socket into a pipefail failure.
  { docker exec "$CONTAINER_NAME" cat /proc/net/tcp /proc/net/tcp6 2>/dev/null || true; } |
    awk -v v4="$REMOTE_HEX" -v v6="$REMOTE_HEX6" \
      'toupper($4) == "01" && (toupper($3) == v4 || toupper($3) == v6) { found = 1 } END { exit !found }'
}

# 1. Container and image.
running || fail CONTAINER=NOT_RUNNING "Container $CONTAINER_NAME is not running."
actual_image="$(docker inspect -f '{{.Config.Image}}' "$CONTAINER_NAME")"
if [[ -n "$EXPECTED_IMAGE" && "$actual_image" != "$EXPECTED_IMAGE" ]]; then
  fail CONTAINER_IMAGE=MISMATCH "Expected $EXPECTED_IMAGE, container runs $actual_image."
fi
say "container=RUNNING image=$actual_image"

# 2. Docker DNS pin.
pin="${MQTT_BROKER_HOST}:${MQTT_BROKER_IP}"
if ! docker inspect -f '{{range .HostConfig.ExtraHosts}}{{println .}}{{end}}' "$CONTAINER_NAME" | grep -Fxq "$pin"; then
  fail DNS_PIN=MISSING "HostConfig.ExtraHosts lacks $pin." \
    "Every deployment sets it from deploy/mqtt-broker.conf (deploy/deploy_backend.py)."
fi
say "dns_pin=OK $pin"

# 3. Resolution inside the container.
resolved="$(docker exec "$CONTAINER_NAME" getent hosts "$MQTT_BROKER_HOST" 2>/dev/null | awk '{ print $1; exit }' || true)"
if [[ "$resolved" != "$MQTT_BROKER_IP" ]]; then
  fail DNS_RESOLUTION=WRONG "$MQTT_BROKER_HOST resolved to '${resolved:-nothing}' inside $CONTAINER_NAME, expected $MQTT_BROKER_IP."
fi
say "dns_resolution=OK $MQTT_BROKER_HOST -> $resolved"

# 4 + 5. The Backend connects on its own schedule after startup: bounded wait.
deadline=$((SECONDS + VERIFY_TIMEOUT_SECONDS))
tcp=NOT_ESTABLISHED
subscription=NOT_GRANTED
while :; do
  running || fail CONTAINER=STOPPED "Container $CONTAINER_NAME stopped while waiting for MQTT."
  if tcp_established; then tcp=ESTABLISHED; else tcp=NOT_ESTABLISHED; fi
  subscription="$(mqtt_state)"
  if [[ "$tcp" == ESTABLISHED && "$subscription" == GRANTED ]]; then
    break
  fi
  if (( SECONDS >= deadline )); then
    if [[ "$tcp" != ESTABLISHED ]]; then
      fail MQTT_TCP=NOT_ESTABLISHED "No ESTABLISHED TCP connection from $CONTAINER_NAME to $MQTT_BROKER_IP:$MQTT_BROKER_PORT within ${VERIFY_TIMEOUT_SECONDS}s." \
        "Check MQTT_ENABLED/MQTT_URI in the environment file, Tailscale on the VPS and the broker listener."
    fi
    fail "MQTT_SUBSCRIPTION=$subscription" "TCP to $MQTT_BROKER_IP:$MQTT_BROKER_PORT is up but the latest MQTT state of this container run is $subscription after ${VERIFY_TIMEOUT_SECONDS}s (expected '$SUBSCRIBED_LOG')." \
      "Check the broker ACL for the Backend principal and its credentials (not printed here)."
  fi
  sleep "$VERIFY_INTERVAL_SECONDS"
done
say "mqtt_tcp=ESTABLISHED $MQTT_BROKER_IP:$MQTT_BROKER_PORT"
say "mqtt_subscriptions=GRANTED"
echo "MQTT_HEALTH=PASS"
echo "BACKEND_MQTT=PASS"
