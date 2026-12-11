# INSTALL

Target: Linux x86_64, Docker Engine with the Compose plugin; 2 CPU cores, 6 GB memory, 20 GB disk.
Every command below uses only `docker`, `tar`, `cat` and `sha256sum`. Nothing is built or pulled: all
images are in the bundle and every service is set to `pull_policy: never`.

- **Console:** `http://<host>:8080/` (sign in with an OPERATOR or SUPERVISOR account). **API:** port 8080.
- **Users file:** `config/users.json` inside the bundle directory (same format as
  `config/users.example.json`). It is mounted read-only into the backends as a secret; it is never
  copied into an image. Replace it and run `docker compose up -d --force-recreate backend-1 backend-2`
  (one at a time for no interruption) to change users.
- Run every command in the bundle directory `geofence-bundle-1.1.0/`.

## 0. Check the downloaded files (optional, recommended)

```
sha256sum -c SHA256SUMS
```

## (a) Start v1.1.0 on an empty database (5 commands)

```
tar -xf geofence-bundle-1.1.0.tar
cd geofence-bundle-1.1.0
docker load -i images/images.tar.gz
cat /path/to/users.json > config/users.json
docker compose up -d --wait
```

`up --wait` returns when the database, both backends, both consoles and the load balancer are healthy
(about 30 seconds). On first start it also creates the database password and the token signing secret
(volume `runtime-secrets`) and applies all migrations (one-shot `migrate` job). The file `.env` selects
v1.1.0 for every service.

## (b) Start v1.0.0 on an empty database

```
tar -xf geofence-bundle-1.1.0.tar
cd geofence-bundle-1.1.0
docker load -i images/images.tar.gz
cat /path/to/users.json > config/users.json
cat env/v1.0.0.env > .env
docker compose up -d --wait
```

## (c) Upgrade a running v1.0.0 to v1.1.0, one instance at a time

The steps of [docs/CR-1.md](docs/CR-1.md), in the same order. The system keeps serving throughout. Each
file in `env/` states the version of every service at that step; `--no-deps` touches only the service
named, `--wait` returns when it is healthy. Stop after any step and roll back as the change record says.

```
docker compose --env-file env/upgrade-1-expand.env run --rm --no-deps migrate
docker compose --env-file env/upgrade-2-backend-1.env up -d --no-deps --wait backend-1
docker compose --env-file env/upgrade-3-backend-2.env up -d --no-deps --wait backend-2
docker compose --env-file env/upgrade-4-consoles.env up -d --no-deps --wait console-1
docker compose --env-file env/upgrade-4-consoles.env up -d --no-deps --wait console-2
docker compose --env-file env/upgrade-4-consoles.env --profile cr1 run --rm --no-deps backfill
docker compose --env-file env/upgrade-6-contract.env run --rm --no-deps migrate
cat env/v1.1.0.env > .env
```

1. Schema step 1 (expand, V3): a few milliseconds of locking; v1.0.0 keeps working.
2. to 5. Backends, then consoles, on v1.1.0. The load balancer sends requests to the other instance while
   one restarts.
6. Backfill of the existing reports. Prints progress (rows/s, ETA) and `backfill finished` at the end.
   Safe to stop (Ctrl+C) and to start again: it resumes where it stopped. Throttle with
   `BACKFILL_PAUSE_MS` (default 100) and `BACKFILL_BATCH` (default 5000) before `docker compose`.
7. Only after "backfill finished": schema steps 4-6 (contract). If run too early it fails without
   changing anything; finish step 6 and run it again.
8. Makes v1.1.0 the default for later `docker compose` commands.

Check at any time: `docker compose ps` (all services running, backends and db `(healthy)`).

## Operating

| Task | Command |
|---|---|
| Status | `docker compose ps` |
| Logs (JSON) | `docker compose logs --since 10m backend-1` |
| Metrics of one backend | `docker compose exec backend-1 curl -s localhost:8081/actuator/prometheus` |
| Totals | `GET /api/v1/stats` with a bearer token |
| Database shell | `docker compose exec db psql -U geofence -d geofence` |
| Stop, keep data | `docker compose down` |
| Remove everything including data | `docker compose down -v` |

Diagnosis of slow ingest, a console that stops updating or a claim that hangs:
[docs/RUNBOOK.md](docs/RUNBOOK.md). Ports: only 8080 is published. Data lives in the Docker volume
`geofence_dbdata`.
