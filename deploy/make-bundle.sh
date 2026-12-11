#!/usr/bin/env bash
# Builds the offline bundle for the release of v1.1.0:
#   out/geofence-bundle-1.1.0.tar   everything the target machine needs (images for v1.0.0 and v1.1.0,
#                                   compose file, load balancer config, version files, docs)
#   out/INSTALL.md                  the same INSTALL.md, readable without unpacking
#   out/SHA256SUMS                  checksums of the two files above (sha256sum format)
# Run from the repository root:  deploy/make-bundle.sh
# The v1.0.0 images are built from the v1.0.0 tag in a separate worktree, the v1.1.0 images from the
# v1.1.0 tag (or the current checkout when the tag does not exist yet), all for linux/amd64.
set -euo pipefail
cd "$(dirname "$0")/.."
ROOT=$PWD
OUT=$ROOT/deploy/bundle/out
NAME=geofence-bundle-1.1.0
STAGE=$OUT/$NAME
POSTGIS=geofence-postgis:16-3.4   # tagged from its pinned digest by build-images.sh
NGINX=geofence-nginx:1.27

build_version() {   # $1 = version, $2 = git ref
  local wt; wt=$(mktemp -d)
  git worktree add -q --detach "$wt" "$2"
  [ -d console/node_modules ] && cp -r console/node_modules "$wt/console/" || true
  (cd "$wt" && deploy/build-images.sh "$1")
  git worktree remove --force "$wt"
}

echo "== images"
build_version 1.0.0 v1.0.0
if git rev-parse -q --verify refs/tags/v1.1.0 >/dev/null; then build_version 1.1.0 v1.1.0; else deploy/build-images.sh 1.1.0; fi
docker image inspect "$POSTGIS" "$NGINX" >/dev/null

echo "== stage"
rm -rf "$OUT" && mkdir -p "$STAGE/images" "$STAGE/config" "$STAGE/docs"
cp deploy/compose.yaml "$STAGE/compose.yaml"
cp -r deploy/nginx deploy/env "$STAGE/"
cp deploy/env/v1.1.0.env "$STAGE/.env"                  # default version of plain "docker compose" commands
cp deploy/config/users.example.json "$STAGE/config/"
cp INSTALL.md "$STAGE/INSTALL.md"
cp docs/CR-1.md docs/RUNBOOK.md "$STAGE/docs/"
cp pack/openapi.yaml "$STAGE/docs/openapi.yaml"

echo "== save images (one archive, loaded with a single docker load)"
docker save geofence-backend:1.0.0 geofence-backend:1.1.0 geofence-console:1.0.0 geofence-console:1.1.0 \
  "$POSTGIS" "$NGINX" | gzip -1 > "$STAGE/images/images.tar.gz"
(cd "$STAGE" && sha256sum images/images.tar.gz > images/SHA256SUMS)

echo "== package"
(cd "$OUT" && tar -cf "$NAME.tar" "$NAME" && rm -rf "$NAME")
cp INSTALL.md "$OUT/INSTALL.md"
(cd "$OUT" && sha256sum "$NAME.tar" INSTALL.md > SHA256SUMS && ls -la && cat SHA256SUMS)
