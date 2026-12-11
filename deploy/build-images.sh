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

echo "== images (linux/amd64)"
docker build --platform linux/amd64 -t "geofence-backend:${VERSION}" backend
docker build --platform linux/amd64 -t "geofence-console:${VERSION}" -f deploy/console/Dockerfile .
for img in "geofence-backend:${VERSION}" "geofence-console:${VERSION}"; do
  echo "$img -> $(docker image inspect "$img" --format '{{.Os}}/{{.Architecture}}')"
done
