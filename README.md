# Geofence monitor

A system that takes in a live position feed for about 3,000 assets, keeps each asset's current
position and track, raises an alert when an asset enters a restricted zone, and lets exactly one
operator claim and resolve each alert, with an append-only audit trail. It runs with no internet
connection: two Spring Boot instances behind nginx, PostgreSQL with PostGIS, and a React console.

The rules hold with two instances, parallel connections, repeated delivery and out-of-order
delivery because **the database enforces them**, not code in one instance's memory.

| | |
|---|---|
| Backend | Java 21, Spring Boot 3.5, plain JDBC, Flyway (`backend/`) |
| Database | PostgreSQL 16 + PostGIS 3.4 |
| Console | React 18, TypeScript (strict), Vite, MapLibre GL, all bundled (`console/`) |
| Delivery | Docker Compose: db, migrate job, backend-1, backend-2, console-1, console-2, nginx load balancer (`deploy/`) |
| Evidence | `docs/evidence/` (measurements, test report), scripts in `tools/bench/` |

Contents: [Run it](#run-it) · [Architecture](#architecture-and-data-flow) · [Rules](#rules-and-how-they-are-enforced) ·
[Decisions](#five-most-important-decisions) · [Data findings](#data-findings) · [Evidence](#evidence) ·
[MariaDB](#running-on-mariadb-or-mysql) · [Limitations](#limitations-and-incomplete-areas) ·
[Effort](#actual-effort) · [AI use](#ai-assisted-development)

**CR-1 (v1.1.0)** adds a mandatory `source_type` to every report (SAT/GND/MOB prefix, else UNKNOWN),
returned as `sourceType` on track points with a `?sourceType=` filter and shown in the console. It is
delivered as expand → roll instances → resumable backfill → contract, with no downtime: see
[docs/CR-1.md](docs/CR-1.md).

Other documents: [INSTALL.md](INSTALL.md) (offline bundle) · [docs/CR-1.md](docs/CR-1.md) (change record) ·
[docs/RUNBOOK.md](docs/RUNBOOK.md) · [docs/AIRGAP-BUILD.md](docs/AIRGAP-BUILD.md)

## Run it

### Offline (the delivery)

Download the release files of tag `v1.1.0` (`geofence-bundle-1.1.0.tar`, `INSTALL.md`, `SHA256SUMS`),
check them with `sha256sum -c SHA256SUMS` and follow [INSTALL.md](INSTALL.md). Nothing is built or
pulled on the target machine. The bundle is produced by `deploy/make-bundle.sh`.

### From source (online, developer machine)

Needs Docker with Compose, JDK 21, Node 20+ and Python 3. On Windows use Git Bash.

```bash
cp /path/to/seed-users.sample.json deploy/config/users.json   # the users file is a secret: never committed
deploy/build-images.sh 1.1.0                                  # jar, console, images (linux/amd64)
cd deploy && docker compose --env-file env/v1.1.0.env up -d --wait   # db, migrate, 2 backends, 2 consoles, lb
```

`--env-file env/v1.1.0.env` selects the version just built (without it Compose starts 1.0.0). To run
v1.0.0, check out the tag `v1.0.0` and use `1.0.0` in both commands.

Console: <http://localhost:8080> (sign in with an OPERATOR or SUPERVISOR account from the users
file). API: `http://localhost:8080/api/v1/...`. Send the feed:

```bash
cd pack && FEED_PASSWORD='<feed password>' python3 replay.py --speed max
```

Tests (Docker must be running; the tests start their own PostGIS with Testcontainers):

```bash
cd backend && ./mvnw test      # 46 tests
cd console && npm ci && npm test
```

Last run: [docs/evidence/test-report.txt](docs/evidence/test-report.txt).

## Architecture and data flow

```mermaid
flowchart LR
    R[replay.py / upstream feed] -- "POST /reports/batch\n(4 parallel connections)" --> LB
    B[Browser console] -- "REST + SSE stream" --> LB
    LB[nginx :8080\nleast_conn, retries\nsame config in every version] --> A1[backend-1]
    LB --> A2[backend-2]
    LB --> C1[console-1\nstatic files]
    LB --> C2[console-2\nstatic files]
    A1 <--> DB[(PostgreSQL + PostGIS\nconstraints, row locks,\naudit trigger)]
    A2 <--> DB
    M[migrate job\nFlyway, runs once] --> DB
    S[secrets-init job] -. db password, token secret .-> V[(secrets volume)]
```

**A position report, end to end**

1. `replay.py` posts up to 1,000 NDJSON lines; nginx forwards to the less busy backend.
2. `RequestIdFilter` sets or echoes `X-Request-Id`; Spring Security checks the JWT has role INGEST.
3. `IngestController` checks Content-Type and size, splits lines; `LineValidator` judges each line on
   its own (R6). No database access in the controller.
4. `IngestService`, **one transaction**, phases in a fixed order:
   1. insert reports `ON CONFLICT (report_id) DO NOTHING RETURNING` (sorted by report id): the rows returned are accepted (R1)
   2. lock the rows of all assets touched with one upsert statement, sorted by asset id (new assets are inserted)
   3. replay the accepted reports in line order against the locked current positions: only a report newer by `(observedAt, reportId)` moves the position (R2)
   4. ask PostGIS which RESTRICTED zones cover each old and new position (`ST_Covers`)
   5. zone in the new set and not in the old one = an entry; insert the alert `ON CONFLICT` on the partial unique index `DO NOTHING` (R3); a trigger writes the OPENED audit entry (R5)
   6. store rejected lines, add to the sharded totals
5. Every instance's `ChangeFeed` reads committed changes every 500 ms and its `StreamHub` pushes them
   over Server-Sent Events to the consoles connected to it.
6. The console's store keeps the newer position; the map redraws once a second.

**A claim, end to end:** click → `POST /alerts/{id}/claim` → `AlertCommandService.claim`, one
transaction: `SELECT … FOR UPDATE` on the alert row, check state, `UPDATE` (status, owner, version+1)
→ the `alert_audit_upd` trigger inserts the CLAIMED entry in the same transaction → commit →
response updates the console at once; other consoles get it through the stream.

## Rules and how they are enforced

| Rule | Mechanism | Test that fails when it is broken |
|---|---|---|
| R1 Exactly-once effect | Primary key `report.report_id`; `INSERT … ON CONFLICT DO NOTHING RETURNING report_id`: only returned rows go on to change positions or raise alerts. Duplicate ids in one request: the first line wins. | `R1ExactlyOnceTest`: the same 50-line batch on 12 connections at once is stored once; re-sent line by line later, nothing changes |
| R2 Event-time order | Asset rows locked (sorted, one statement) for the whole transaction; reports replayed in line order; a report moves the position only if `(observedAt, reportId)` is newer. Late reports go to the track only and are never checked for zone entry. | `R2EventTimeOrderTest`: late, tied, out-of-order-in-one-request and shuffled parallel delivery (verified to fail when the newer-than check is removed) |
| R3 One active alert | Partial unique index `alert(asset_id, zone_id) WHERE status IN ('OPEN','CLAIMED')`; alerts inserted `ON CONFLICT … DO NOTHING` | `R3OneActiveAlertTest`: 16 parallel requests re-entering one zone leave one active alert; a direct second INSERT is refused by the database |
| R4 One owner | `SELECT … FOR UPDATE` on the alert row, state checked under the lock; CHECK constraint ties status to owner columns | `R4OneOwnerTest`: 20 operators claim at the same moment, exactly one 200 and 19 × 409 `ALERT_ALREADY_CLAIMED`, 5 rounds (verified to fail without `FOR UPDATE`) |
| R5 Audit trail | Triggers on `alert` write the entry in the same transaction; the only allowed change to an alert is a legal state transition with version+1; `alert_audit` refuses UPDATE, DELETE and TRUNCATE | `R5AuditTest`: full trail, repeats add nothing, append-only, and a failing audit insert rolls back the claim |
| R6 Bad input isolated | Each line validated in memory before any database work; rejected lines stored in `rejected_line` (code, detail, raw line, request id, time) inside the same transaction; `GET /api/v1/rejections` (SUPERVISOR) to inspect them | `R6BadInputIsolatedTest`: 8 kinds of bad line next to good ones in one request; 1,600 bad lines in parallel with good batches |
| Alert rule | `ST_Covers` on normalised zones; entry = in the new position's zone set and not the old one's | `AlertRuleTest`: hole, second part, overlap, advisory, both sides of 180, staying inside, no interpolation |

The ingest phases always take locks in the same order (report keys sorted, then asset rows sorted,
then one stats shard), so two batches cannot deadlock each other. PostgreSQL would still detect and
abort a deadlock; `replay.py` re-sends and R1 makes that safe.

## Five most important decisions

1. **The database enforces the rules** (keys, a partial unique index, row locks, triggers).
   *Rejected:* locks or caches in the application (one instance cannot see the other's memory);
   a distributed lock in Redis (an extra component the client must operate, and a second source of
   truth that can disagree with the database).
2. **One transaction per batch, with a fixed lock order.** 1,000 lines cost about 8 statements, and
   10,000+ lines/s through two instances.
   *Rejected:* one transaction per line (simpler, but one commit per line: about 1,000 commits per
   request instead of one; not measured); a queue or Kafka in
   front of a single writer (another component, and the HTTP response could no longer report
   accepted/duplicate per line).
3. **Live updates by polling the shared database** for committed changes (every changed row stores
   the id of its transaction; each poll reads the window up to `pg_snapshot_xmin`, so every change in
   it is committed and none is skipped).
   *Rejected:* `LISTEN/NOTIFY` (notifications are lost while an instance reconnects, 8 kB payload
   limit, one notification per change at 1,500 changes/s); a message broker (extra component).
   Cost: up to 500 ms of delay, and a very long transaction delays the stream.
4. **Zones and the point-in-zone test in PostGIS,** with zones normalised once by a migration
   (Z-08 split at 180 degrees, rings re-oriented).
   *Rejected:* testing in Java with zones cached per instance (two copies of the geometry rules, and
   the antimeridian handling would be hand-written).
5. **Strict input rules where the contract is silent:** numbers given as strings are rejected, an
   observedAt more than 5 minutes after server time is rejected (a 2031 report would otherwise stay
   the newest for years and freeze the asset), a reused reportId with different content is a
   duplicate but is counted (`conflictingDuplicates`) and logged.
   *Rejected:* coercing values (hides upstream faults), rejecting old timestamps (the feed is a
   recording; old reports are legitimately late).

Smaller ones: the load balancer is a stock nginx whose configuration is the same in every version, and
the console is served by two small instances behind it, so an upgrade never restarts the only
published port (restarting all four instances one at a time under load: 62,539 requests, 0 failed);
migrations run as a one-shot job, never at application start (two instances must not
race, and CR-1 steps must run in order); the audit trail is a trigger (cannot be skipped, at the cost
of logic in the database); tokens are stateless JWTs signed with a shared secret (either instance
accepts them); the console keeps live data outside React state so the update rate does not decide
the render rate; the stream is read with `fetch` so the token is never in a URL or an access log.

## Data findings

Feed: 225,748 lines → 215,962 accepted, 8,920 duplicates, 866 rejected.

| Finding | Count | What the system does |
|---|---|---|
| **Z-08 Hotel Line crosses 180 degrees** (179.3 to -179.4) and is not split | 1 zone | Read as-is it is a 358.7-degree-wide box that covers almost every asset. Split into two parts when loaded (`ST_ShiftLongitude` + `ST_WrapX`): 4 alerts on Z-08 instead of thousands. Test with a point far away that an unsplit zone would catch. |
| Z-02 ring is clockwise (RFC 7946 wants counter-clockwise) | 1 zone | Re-oriented when loaded |
| Overlapping zones (Z-04, Z-05), a hole (Z-03), two parts (Z-06), an L-shape (Z-07), a tiny zone (Z-11) | 5 zones | Handled by PostGIS; each has a test |
| Exact duplicate lines | 8,920 | Duplicates (R1) |
| Reports older than the asset's current position | 11,297 | Track only (R2) |
| Same asset, same observedAt, different reportId | 3,735 | Tie broken by reportId so both instances choose the same position |
| Same reportId sent again with coordinates shifted 0.5 degrees | 5 | Duplicate (reportId is the identity), counted in `conflictingDuplicates` and logged. Which copy arrives first is not predictable under parallel delivery: documented limitation |
| Truncated JSON, bare strings (`"heartbeat"`) | 261 + 20 | MALFORMED_JSON |
| Missing, null or empty required fields | ~230 | MISSING_FIELD |
| Coordinates `"N/A"`, `{}`, `[]`, `true`; out of range (lon -761) | 62 + 160 | INVALID_COORDINATE |
| Numbers as strings (`"34.51601"`) | 12 | Rejected: the contract types them as numbers |
| assetIds with `<script>`, SQL injection text, lowercase, accents | 30 | INVALID_FIELD; the console renders all text as text |
| Timestamps `yesterday`, month 13, `02/11/2026`, epoch numbers, no offset | ~100 | INVALID_TIMESTAMP |
| Year 2031 | 3 | Rejected (more than 5 minutes ahead) |
| Year 1970 | 3 | Accepted: simply late |
| `+04:00` offsets | 9 | Accepted, stored and returned as UTC |
| Position (0, 0); jumps to (20, 150), 3,000 km in 10 s | 5; 4 | Accepted: they pass every stated rule. See limitations |
| Source `XYZ-9`; no source | 72; 145 | UNKNOWN in CR-1 |
| Extra fields `altM`, `meta` | 144 | Ignored |
| `headingDeg: 360.0` | some | Shown as 0 degrees |
| Assets on both sides of 180 | 28 | Viewport query handles minLon > maxLon; the map draws west longitudes past 180 |

## Evidence

Measured on a 2-vCPU cloud workspace with every container, `replay.py` and the browser on the same
machine. The ingest and viewport numbers are taken again on my laptop in the interview; the scripts
are in `tools/bench/`.

| What | Result | Target | File |
|---|---|---|---|
| Ingest, `replay.py --speed max`, 4 connections, through nginx | **10,493 lines/s**, 0 HTTP errors | ≥ 2,000 | [ingest-replay-max.txt](docs/evidence/ingest-replay-max.txt) |
| Second replay of the same feed | 0 accepted, 224,882 duplicates, no change | R1 | same file |
| Viewport, 1,000 assets matching, sequential | p95 **18 ms** | p95 < 100 ms | [viewport-latency.txt](docs/evidence/viewport-latency.txt) |
| Viewport, 1,000 matching, 4 parallel clients | p95 **53 ms** | | same file |
| Query plans | viewport: GiST index (small boxes), sequential scan when the box holds 75% of all assets (planner's right call on 3,000 rows); track: `report_asset_time_ix`; alerts: primary key | | [query-plans.txt](docs/evidence/query-plans.txt) |
| Console at 5× replay (~1,500 updates/s), panning and zooming every 3 s | **0** main-thread tasks over 200 ms (longest 140 ms), median 42 frames/s | none > 200 ms | [console-profile.txt](docs/evidence/console-profile.txt), [screenshot](docs/evidence/console-5x.png) |
| Accessibility, axe-core WCAG 2.1 A/AA | **0 violations** on sign-in, console with alerts, resolve form; keyboard-only claim works; focus outline visible | WCAG 2.1 AA | [console-checks.txt](docs/evidence/console-checks.txt) |
| 30 s network loss (load balancer frozen) | warning after 11 s, back to Live without reload, a claim made meanwhile is shown | correct again without reload | same file |
| No external requests | browser contacted only `localhost:8080`; CSP `default-src 'self'` blocks anything else; every service `pull_policy: never` | none | [nginx config](deploy/nginx/default.conf) |
| CR-1 upgrade v1.0.0 → v1.1.0 under traffic, INSTALL.md (c) verbatim from the bundle | **0 failed requests** (43,524 reads, 50,000 ingested lines); backfill 16,000-18,600 rows/s with live ingest; locks 10-51 ms per DDL step | no failed request | [bundle-install-test.txt](docs/evidence/bundle-install-test.txt), [cr1-upgrade-rehearsal.txt](docs/evidence/cr1-upgrade-rehearsal.txt) |
| Offline install, clean machine, different users file | v1.1.0 healthy in 18 s with the 5 commands of INSTALL.md (a); bundle 407 MB | bundle loads and starts | same file |

Bottleneck at higher rates: one CPU core per backend parsing JSON plus PostgreSQL's commit rate; the
throughput is well above target, so no tuning was done. The console's longest tasks are the
once-a-second map redraw (`setData` of 3,000 features) and alert-list renders during alert bursts.

Screen reader: new alerts are announced as one grouped sentence every 5 seconds at most
("7 new alerts"), the zone table and asset search give a non-map way to find assets, and selecting an
asset moves focus to its details.

## Operations

- **Health:** `GET /health` per instance (200 only when the database is reachable); Compose health
  checks use it.
- **Logs:** JSON to stdout with `timestamp`, `level`, `logger`, `message`, `requestId`; one access
  line per request (method, path, status, duration; no query string, no headers). nginx logs JSON with
  the same request id.
- **Metrics:** Prometheus format on the management port 8081 (not exposed by the load balancer):
  `ingest_lines_total{outcome}`, `ingest_rejections_total{code}`, `alerts_opened_total`,
  `http_server_requests_seconds`, JVM and connection pool. Read them inside the environment:
  `docker compose exec backend-1 curl -s localhost:8081/actuator/prometheus`. Running totals for
  all instances: `GET /api/v1/stats`. See [docs/RUNBOOK.md](docs/RUNBOOK.md).
- **Secrets:** the users file is mounted as a Compose secret; the database password and the token
  signing secret are generated on first start into a volume shared only with db and backends. No
  secret is in an image, the repository or a log.
- **Least privilege:** non-root users, read-only root filesystems, all capabilities dropped on the
  backends, `no-new-privileges`, no host network, no Docker socket, no mount outside the bundle
  directory.

## Running on MariaDB or MySQL

These parts depend on PostgreSQL behaviour:

- **Partial unique index (R3).** MariaDB has none. Same guarantee: a generated column
  `active_key = IF(status IN ('OPEN','CLAIMED'), CONCAT(asset_id, '|', zone_id), NULL)` with a unique
  index (unique indexes allow many NULLs).
- **`INSERT … ON CONFLICT DO NOTHING RETURNING` (R1).** MariaDB has `INSERT IGNORE` and (10.5+)
  `RETURNING`; MySQL has no `RETURNING`. Same guarantee: insert, then select which of the batch's
  report ids belong to this request (or insert into a staging table and compare).
- **Locking assets with one upsert and `xmax = 0`.** Replace with `INSERT IGNORE` of the new
  assets followed by `SELECT … FOR UPDATE … ORDER BY asset_id`. InnoDB gap locks make lock order even
  more important; keep the sorted order.
- **Triggers for the audit trail (R5).** MariaDB triggers work the same way; the append-only rule
  becomes a `BEFORE UPDATE/DELETE` trigger that `SIGNAL`s an error, plus revoking UPDATE/DELETE from
  the application user.
- **PostGIS.** MariaDB spatial functions work on planar geometry: `ST_Contains` plus an explicit
  boundary check replaces `ST_Covers`, and Z-08's split at 180 moves into the zone loader.
- **Live stream (`xid8`, `pg_snapshot_xmin`).** No equivalent. Use a change table written in the same
  transaction with an `AUTO_INCREMENT` id, and read only ids below the smallest id of any still-open
  writer (or poll with a small overlap and de-duplicate by version).
- **`timestamptz`.** Store UTC in `DATETIME(3)` and set the session time zone to UTC.

## Limitations and incomplete areas

- Positions that pass every rule but are implausible ((0, 0), 3,000 km jumps in 10 s) are accepted and
  can open alerts. A speed plausibility check would need a rule from the client.
- A reused reportId with different content: whichever copy is stored first wins, and under parallel
  delivery that is not predictable. The conflict is counted and logged.
- Alert paging is by alert id. An alert committed while a client is paging may have a smaller id
  than the cursor and be missed by that one pass.
- The live stream checks every 500 ms; a very long transaction delays (never loses) updates.
- The console redraws all 3,000 assets once a second; with far more assets it would need clustering or
  viewport-only loading. It reloads all active alerts after a reconnect.
- Kubernetes manifests, CI pipeline and a base map were not done (all "Could").
- Login has no rate limiting or account lockout.

## Actual effort

About **10-12 hours** of my own time, most of it **testing**: running the system and the full feed on
my Windows laptop, trying the console as an operator and a supervisor, the two-operator conflict, the
connection-loss banner, the offline install test with Wi-Fi off and a different users file, and
checking the bundle and the release. The rest went to reading the brief and the pack, setting up the
laptop (Docker Desktop, WSL2), and the design decisions. Testing on my laptop found two real defects
that had passed in the AI's environment (see AI-assisted development). The AI assistant's working
time came on top: roughly 12-15 hours across the sessions, writing most of the code, tests and
documents under my direction.

## AI-assisted development

**Tools.** Claude (Anthropic) in claude.ai, with a cloud code workspace that could run Maven, Docker
and a headless browser. I described the brief and the decisions, the assistant wrote code, tests and
scripts and ran them, and I reviewed the design choices, ran everything on my own Windows laptop and
checked the results against the brief. No rules or instruction files were given to the agent; the
instructions were the brief, the candidate pack and our conversation.

**Cases where the output was wrong, unsafe or not good enough:**

| What was wrong | How it was noticed | What changed |
|---|---|---|
| The Compose health check (`pg_isready` over the local socket) reported the database healthy during the image's first-time setup; on my laptop the migrate job failed with "Connection refused" | First start on my Windows laptop failed; migrate log | Health check over TCP (`-h 127.0.0.1`) and connection retries in the migrate job |
| The map was created with `renderWorldCopies: false`, which stops MapLibre at 180 degrees: Z-12, the east half of Z-08 and assets east of 180 were off-screen | My screenshot: zones missing compared with the zone table | World copies on; the area is fitted after layout |
| The live stream warned only after 35 s of silence, longer than the brief's 30-second network-loss test, so an operator could miss the outage | Automated outage test | Heartbeat every 5 s, warning after 12 s |
| The load balancer benched a just-restarted backend for 3 s after refused connections (`max_fails=1`); stopping the other backend inside that window gave 6 failed requests during the upgrade rehearsal. nginx also resolved container names only at start | Upgrade rehearsal under traffic counting failed requests | `max_fails=0` (a refused connection is retried on the other instance at once) and names re-resolved every 5 s; the rehearsal then had 0 failed requests |
| Per-batch state was stored in a field of the shared (singleton) ingest service: parallel requests would have overwritten each other | Review before the first compile | State passed as a return value |
| Four controllers ran SQL directly, against the house convention "controllers do no data access"; the zone names required on the map were missing | Re-reading the brief line by line against the code | Queries moved to services; zone labels added |
| After a claim the result message was shown on the alert's row, which then moved to another list, so the message disappeared | Browser test of the claim flow | Message at the top of the alert panel |
| Flyway read `${` in the embedded zone GeoJSON as a placeholder and the migration failed | First migration run | Placeholder replacement off |
| Rewriting the commit author also reset every commit's time, hiding how the work evolved | Checked `git log` dates | Redone keeping the original times |

I can explain and change every part of this repository; the interview's live change is done without
AI.
