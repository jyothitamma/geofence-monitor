#!/usr/bin/env bash
# Builds both images for linux/amd64 (the target machine). Run from the repository root:
#   deploy/build-images.sh 1.0.0
set -euo pipefail
VERSION="${1:?usage: deploy/build-images.sh VERSION}"
cd "$(dirname "$0")/.."

echo "== backend jar"
(cd backend && ./mvnw -q -B -DskipTests package)

echo "== console"
if [ -f console/package.json ]; then
  (cd console && npm ci --no-audit --no-fund && npm run build)
else
  mkdir -p console/dist
  echo '<!doctype html><title>Console</title><p>The console is not built yet.</p>' > console/dist/index.html
fi

echo "== third-party images, pinned by digest, tagged with fixed local names used by compose.yaml"
pin() {   # $1 = image@digest, $2 = local tag
  docker image inspect "$1" >/dev/null 2>&1 || docker pull --platform linux/amd64 "$1"
  docker tag "$1" "$2"
}
pin postgis/postgis:16-3.4@sha256:44126d872ac91993766c341e369c539e8196614321765d36a6f1bab0419a5fa5 geofence-postgis:16-3.4
pin nginx:1.27-alpine@sha256:65645c7bb6a0661892a8b03b89d0743208a18dd2f3f17a54ef4b76fb8e2f2a10 geofence-nginx:1.27

echo "== images (linux/amd64)"
docker build --platform linux/amd64 -t "geofence-backend:${VERSION}" backend
docker build --platform linux/amd64 -t "geofence-console:${VERSION}" -f deploy/console/Dockerfile .
for img in "geofence-backend:${VERSION}" "geofence-console:${VERSION}"; do
  echo "$img -> $(docker image inspect "$img" --format '{{.Os}}/{{.Architecture}}')"
done
