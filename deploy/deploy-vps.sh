#!/usr/bin/env bash
set -Eeuo pipefail

# Deploy the backend from the checked-out main branch on the VPS.
# The real application environment is intentionally kept outside Git.

APP_DIR="${APP_DIR:-/opt/hsmibot}"
ENV_FILE="${ENV_FILE:-/opt/hsmibot/.env}"
BRANCH="${DEPLOY_BRANCH:-main}"
CONTAINER_NAME="${CONTAINER_NAME:-hsmibot-be}"
IMAGE_NAME="${IMAGE_NAME:-hsmibot-be}"
HEALTH_URL="${HEALTH_URL:-http://127.0.0.1:8080/swagger-ui.html}"
# Docker's resolver on the VPS returns a public address for the Tailscale MagicDNS name of
# the broker. Pin it to the Tailscale IP inside the container; this lives here (in Git) so
# every deployment recreates the container with the pin.
MQTT_BROKER_HOST="${MQTT_BROKER_HOST:-hsmibot-vps.tailefcec3.ts.net}"
MQTT_BROKER_IP="${MQTT_BROKER_IP:-100.118.254.28}"
MQTT_BROKER_PORT="${MQTT_BROKER_PORT:-8883}"

cd "$APP_DIR"

IMAGE_TAG="${DEPLOY_IMAGE_TAG:-$(git rev-parse --short HEAD)}"
IMAGE="${IMAGE_NAME}:${IMAGE_TAG}"

if [[ ! -f "$ENV_FILE" ]]; then
  echo "Missing environment file: $ENV_FILE" >&2
  exit 1
fi

if [[ "${DEPLOY_SKIP_PULL:-0}" != "1" ]]; then
  if ! git diff --quiet || ! git diff --cached --quiet; then
    echo "Refusing to deploy: $APP_DIR has local changes. Change deploy files in Git, not on the VPS." >&2
    exit 1
  fi
  git pull --ff-only origin "$BRANCH"
  # Re-read this script after git pull so changes to the deploy script apply now.
  exec env DEPLOY_SKIP_PULL=1 bash "$APP_DIR/deploy/deploy-vps.sh" "$@"
fi

docker build --pull -t "$IMAGE" .

if docker container inspect "$CONTAINER_NAME" >/dev/null 2>&1; then
  docker rm -f "$CONTAINER_NAME" >/dev/null
fi

docker run -d \
  --name "$CONTAINER_NAME" \
  --restart unless-stopped \
  --env-file "$ENV_FILE" \
  --add-host="${MQTT_BROKER_HOST}:${MQTT_BROKER_IP}" \
  -p 8080:8080 \
  -v hsmibot_faces:/app/var/private-faces:z \
  -v hsmibot_maps:/app/var/private-maps:z \
  "$IMAGE" >/dev/null

ready=0
for _ in {1..30}; do
  if curl --fail --silent --show-error --max-time 3 "$HEALTH_URL" >/dev/null; then
    ready=1
    break
  fi
  sleep 2
done
if [[ "$ready" != 1 ]]; then
  echo "Backend did not become ready: $HEALTH_URL" >&2
  docker logs --tail 120 "$CONTAINER_NAME" >&2 || true
  exit 1
fi

# HTTP readiness says nothing about MQTT: the deployment fails unless the broker session is proven.
CONTAINER_NAME="$CONTAINER_NAME" EXPECTED_IMAGE="$IMAGE" MQTT_BROKER_HOST="$MQTT_BROKER_HOST" \
  MQTT_BROKER_IP="$MQTT_BROKER_IP" MQTT_BROKER_PORT="$MQTT_BROKER_PORT" \
  bash "$APP_DIR/deploy/verify-backend-mqtt.sh"

echo "Backend deployed: $IMAGE"
docker ps --filter "name=^/${CONTAINER_NAME}$" --format 'status={{.Status}} image={{.Image}}'
