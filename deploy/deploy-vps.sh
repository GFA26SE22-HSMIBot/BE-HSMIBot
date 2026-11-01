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

cd "$APP_DIR"

IMAGE_TAG="${DEPLOY_IMAGE_TAG:-$(git rev-parse --short HEAD)}"
IMAGE="${IMAGE_NAME}:${IMAGE_TAG}"

if [[ ! -f "$ENV_FILE" ]]; then
  echo "Missing environment file: $ENV_FILE" >&2
  exit 1
fi

if [[ "${DEPLOY_SKIP_PULL:-0}" != "1" ]]; then
  git diff --quiet
  git diff --cached --quiet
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
  -p 8080:8080 \
  -v hsmibot_faces:/app/var/private-faces:z \
  -v hsmibot_maps:/app/var/private-maps:z \
  "$IMAGE" >/dev/null

for attempt in {1..30}; do
  if curl --fail --silent --show-error --max-time 3 "$HEALTH_URL" >/dev/null; then
    echo "Backend deployed: $IMAGE"
    docker ps --filter "name=^/${CONTAINER_NAME}$" --format 'status={{.Status}} image={{.Image}}'
    exit 0
  fi
  sleep 2
done

echo "Backend did not become ready: $HEALTH_URL" >&2
docker logs --tail 120 "$CONTAINER_NAME" >&2 || true
exit 1
