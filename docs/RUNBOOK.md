# Runbook

Everything below uses only what is inside the environment: `docker compose`, the containers' own
tools (`curl` in the backend image, `psql` in the db image) and the API. Run commands in the bundle
directory (or `deploy/` in the repository). `$TOKEN` is a SUPERVISOR token from `POST /api/v1/auth/login`.

**First look, whatever the symptom**

```
docker compose ps                                   # all running? backends (healthy)?
docker compose logs --since 10m backend-1 | grep -E '"level":"(WARN|ERROR)"' | tail -20
curl -s localhost:8080/api/v1/stats -H "Authorization: Bearer $TOKEN"
```

A request id from a console error or a client (`X-Request-Id`) finds every line of that request:
`docker compose logs lb backend-1 backend-2 | grep <request id>`.

## Slow ingest

1. **Is the rate really low?** Sample twice, 10 s apart: `received` in `/api/v1/stats` (all instances),
   or per instance: `docker compose exec backend-1 curl -s localhost:8081/actuator/prometheus | grep '^ingest_lines_total'`.
2. **Both instances taking traffic?** `docker compose logs --since 1m backend-1 | grep -c '"logger":"access"'`
   (and backend-2) should be similar. If one is near 0 it is down or unhealthy: `docker compose logs backend-2 | tail -50`.
3. **Requests failing?** `grep '"status":5'` in the lb log; `ERROR` lines with stack traces in the
   backend logs. `replay.py` re-sends after timeouts, which shows as rising `duplicates`.
4. **Database waiting on locks?**
   ```
   docker compose exec db psql -U geofence -d geofence -c "select pid, now()-xact_start as age, wait_event_type, wait_event, left(query,80) from pg_stat_activity where datname='geofence' and state<>'idle' order by age desc;"
   ```
   Long `Lock` waits: look for a long open transaction (a manual `psql` session, a backfill) and end it
   with `select pg_terminate_backend(<pid>);`. The db log also prints lock waits over 1 s and
   statements over 500 ms: `docker compose logs db | tail -50`.
5. **Connection pool exhausted?** `hikaricp_connections_pending` > 0 in the metrics: the database is
   the bottleneck (step 4), not the backend.
6. **Resources:** `docker stats --no-stream` (CPU at 100% on db or backends, memory near limit).

## Console stops updating

1. **What does the console show?** An orange "Live updates interrupted" banner means it has lost the
   stream and is retrying on its own; "● Live" with a frozen map means data is not changing upstream.
2. **Is data still arriving?** `received` in `/api/v1/stats` growing? If not, the problem is the feed
   (see Slow ingest), not the console.
3. **Is the stream served?**
   `curl -sN localhost:8080/api/v1/stream -H "Authorization: Bearer $TOKEN" | head -5` should show a
   `hello` event and a `heartbeat` every 5 s. Nothing: check `docker compose logs lb` and both backends.
4. **Is the change feed stuck?** It only moves past transactions that have finished. A transaction
   left open (step 4 of Slow ingest, look for `idle in transaction`) holds it back: end it.
   `WARN Change feed poll failed` in a backend log means it cannot reach the database.
5. **Token expired?** Tokens last 8 hours; the console then returns to the sign-in screen.
6. A browser stays wrong after the network is back: reload once and note the time and request id for
   the investigation.

## A claim hangs

A claim waits for the row lock on that alert (`SELECT … FOR UPDATE`) and normally takes milliseconds.

1. **Who holds the lock?**
   ```
   docker compose exec db psql -U geofence -d geofence -c "select a.pid, now()-a.xact_start as age, a.state, left(a.query,80), pg_blocking_pids(a.pid) as blocked_by from pg_stat_activity a where a.datname='geofence' and a.wait_event_type='Lock';"
   ```
   `blocked_by` names the session holding the lock; its row in `pg_stat_activity` shows what it is
   (often a manual session left `idle in transaction`). End it with `pg_terminate_backend`.
2. **Is it the load balancer or the backend?** Find the claim's request id in `docker compose logs lb`;
   the matching backend line shows status and duration. No backend line: the backend is not answering
   (`docker compose ps`, its logs).
3. **What state is the alert in?** `curl -s localhost:8080/api/v1/alerts/<id>/audit -H "Authorization: Bearer $TOKEN"`
   shows every change and who made it.
