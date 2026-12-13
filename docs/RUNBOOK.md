# Runbook

Uses only what is inside the environment: `docker compose`, the containers' own `curl` and `psql`, and
the API. Run in the bundle directory (`deploy/` in the repository). `$TOKEN`: a SUPERVISOR token from
`POST /api/v1/auth/login`. `PSQL` below stands for `docker compose exec db psql -U geofence -d geofence -c`.

**First look, whatever the symptom.** `docker compose ps` (all up? backends `(healthy)`?);
`docker compose logs --since 10m backend-1 | grep -E '"level":"(WARN|ERROR)"'`;
`curl -s localhost:8080/api/v1/stats -H "Authorization: Bearer $TOKEN"`. A request id from a client or
console error finds every log line of that request: `docker compose logs lb backend-1 backend-2 | grep <id>`.

## Slow ingest

1. **Measure.** `received` in `/api/v1/stats`, twice, 10 s apart (all instances); per instance:
   `docker compose exec backend-1 curl -s localhost:8081/actuator/prometheus | grep ^ingest_lines_total`.
2. **Both instances serving?** `docker compose logs --since 1m backend-1 | grep -c '"logger":"access"'`, same
   for backend-2: similar counts. Near 0: that instance is down; read its logs.
3. **Errors?** `"status":5` in the lb log, `ERROR` with stack traces in backend logs. Rising `duplicates`
   means `replay.py` is re-sending after timeouts.
4. **Lock waits in the database?**
   `PSQL "select pid, now()-xact_start age, state, wait_event_type, left(query,60) from pg_stat_activity where datname='geofence' and state<>'idle' order by age desc"`.
   A long-open transaction (often `idle in transaction`, a manual session or a backfill) holds others
   back: `PSQL "select pg_terminate_backend(<pid>)"`. The db log also shows lock waits over 1 s and
   statements over 500 ms: `docker compose logs db | tail -50`.
5. **Pool or resources.** `hikaricp_connections_pending` > 0 in the metrics: the database is the
   bottleneck (step 4). `docker stats --no-stream`: CPU at 100% or memory near its limit.

## Console stops updating

1. **Read the banner.** Orange "Live updates interrupted": the console lost the stream and retries by
   itself. "● Live" with a frozen map: data is not changing upstream.
2. **Is data arriving?** `received` in `/api/v1/stats` not growing: a feed problem (see Slow ingest).
3. **Is the stream served?** `curl -sN localhost:8080/api/v1/stream -H "Authorization: Bearer $TOKEN" | head -5`
   shows `hello`, then `heartbeat` every 5 s. Nothing: check the lb and backend logs.
4. **Change feed held back?** It only moves past finished transactions: end a long `idle in transaction`
   session (Slow ingest, step 4). `WARN Change feed poll failed` in a backend log: database unreachable.
5. Tokens last 8 hours; the console then returns to sign-in. Still wrong after the network is back:
   reload once and note the time and request id.

## A claim hangs

A claim waits for the alert's row lock (`SELECT … FOR UPDATE`), normally milliseconds.

1. **Who holds the lock?**
   `PSQL "select pid, now()-xact_start age, state, left(query,60), pg_blocking_pids(pid) blocked_by from pg_stat_activity where wait_event_type='Lock'"`.
   `blocked_by` is the session holding the lock; look it up in `pg_stat_activity` and end it with
   `pg_terminate_backend`.
2. **Load balancer or backend?** Find the claim's request id in `docker compose logs lb`; the matching
   backend line shows status and duration. No backend line: that backend is not answering.
3. **What happened to the alert?** `curl -s localhost:8080/api/v1/alerts/<id>/audit -H "Authorization: Bearer $TOKEN"`
   lists every change and who made it.
