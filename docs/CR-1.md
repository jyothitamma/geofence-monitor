# CR-1 change record: source type for every report (v1.0.0 → v1.1.0)

**Change.** Every report gets `source_type` (SAT… = SATELLITE, GND… = GROUND, MOB… = MOBILE, anything
else or no source = UNKNOWN; prefix, case-sensitive), mandatory for old and new rows; returned as
`sourceType` on track points with a `?sourceType=` filter, shown in the console; `openapi.yaml` 1.1.0.

**Approach: expand → roll instances → backfill → contract.** A trigger added in the first step derives
the value on every insert, so v1.0.0 instances (which do not know the column) write complete rows too:
from step 1 on, only rows older than step 1 need filling. v1.1.0 reads fall back to deriving the value
from `source` for rows the backfill has not reached, so its answers never depend on backfill progress.
Every DDL step sets `lock_timeout = 3s`: if it cannot get its lock quickly it fails instead of queueing
(a queued ACCESS EXCLUSIVE request would block all writes behind it), and is simply run again.

**Rehearsal** ([evidence](evidence/cr1-upgrade-rehearsal.txt)): the INSTALL.md commands run against a
loaded v1.0.0 while `replay.py` ingested and 6 read endpoints were polled: **0 failed requests**
(60,000 lines in 240 batches, 42,730 reads). 2 vCPU, 6 GB, all on one machine.

| # | Step (INSTALL.md (c)) | Locks and for how long (measured) | Verify | Roll back |
|---|---|---|---|---|
| 1 | **Expand**: migrate job to V3. Adds nullable `source_type` (no default: catalogue only, no rewrite), value CHECK `NOT VALID`, `source_type_of()`, insert trigger, progress table | ACCESS EXCLUSIVE on `report`, **51 ms** total (V3); no scan | `\d report` shows column and trigger; new rows have a value: `select count(*) from report where received_at > '<step time>' and source_type is null` = 0 | `DROP TRIGGER report_source_type_trg ON report; DROP FUNCTION report_set_source_type(); ALTER TABLE report DROP COLUMN source_type; DROP FUNCTION source_type_of(text); DROP TABLE cr1_backfill_progress; DELETE FROM flyway_schema_history WHERE version='3';` (each lock milliseconds) |
| 2 | backend-1 to v1.1.0, wait for `(healthy)` | none in the database. nginx sends requests to backend-2 while backend-1 restarts; graceful shutdown finishes in-flight requests | `docker compose ps`; `GET /api/v1/assets/{id}/track` returns `sourceType` | start backend-1 again with v1.0.0 (previous env file) |
| 3 | backend-2 to v1.1.0, wait for `(healthy)` | none | as step 2 | as step 2 |
| 4 | console-1, then console-2 to v1.1.0 | none | console asset detail shows "Source type" | previous env file for that console |
| 5 | **Backfill** job: `docker compose … run --rm backfill` | row locks only, on one batch of 5,000 rows for one short transaction (~100–300 ms); no table lock. Ingest never updates `report` rows, so they never wait on each other | JSON progress log (rows/s, ETA); `select * from cr1_backfill_progress` | stop at any time (Ctrl+C or `docker compose stop`): the batch in progress rolls back, the next run resumes from the saved key. Values are derived, so leaving them is harmless; full rollback = step 1 |
| 6 | **Contract**: migrate job to latest. V4 `CHECK (source_type IS NOT NULL) NOT VALID`; V5 `VALIDATE` both CHECKs; V6 `SET NOT NULL` (uses the validated CHECK, no scan), drop helper CHECK | V4 ACCESS EXCLUSIVE **10 ms**; V5 SHARE UPDATE EXCLUSIVE (reads and writes continue) for the scan: **0.37 s** at 1 M rows, ~2 s at 5 M; V6 ACCESS EXCLUSIVE **18 ms** | `\d report`: `source_type text not null`; `pg_constraint`: `report_source_type_ck` validated | V6: `ALTER TABLE report ALTER COLUMN source_type DROP NOT NULL;` V4/V5: `ALTER TABLE report DROP CONSTRAINT report_source_type_nn;` then delete the matching `flyway_schema_history` rows |

**Must be true before step 6:** the backfill job has logged `backfill finished` (`finished_at` set in
`cr1_backfill_progress`) and the trigger from step 1 is in place. All instances on v1.1.0 is not
required for correctness (the trigger fills v1.0.0 writes) but is the normal order. If step 6 runs too
early, V5 fails because of the NULL rows and changes nothing (V4's constraint is harmless: new rows are
always filled); finish the backfill and run step 6 again. This is covered by `Cr1UpgradeTest`.

**Backfill duration at 500 million rows.** Measured with live ingest running: **18,629 rows/s** on a
5-million-row table (1.2 GB) and 10,983 rows/s on 1 million rows, batch 5,000, pause 100 ms, on 2 vCPU
shared with the whole system. 500,000,000 / 11,000–18,600 ≈ **7.5 to 12.5 hours** on comparable
hardware; on production storage the disk decides. VALIDATE at 500 M rows: est. 3 minutes (linear from
5 M) to about 20 minutes if the table is far larger than memory; it blocks no reads or writes.

**How the backfill is kept from hurting live traffic.**
- Small batches in short transactions, walking the primary key (keyset), so a batch touches only the
  rows it updates; only NULL rows are written.
- A pause after every batch (`BACKFILL_PAUSE_MS`, default 100), doubled while a batch takes over 1 s;
  `BACKFILL_BATCH` and the pause can be changed between runs, or the job stopped and resumed off-peak.
- `lock_timeout 2s` and `statement_timeout 60s`: it backs off instead of waiting behind or holding up
  anything else; failed batches are retried with a growing delay.
- Watch while it runs: ingest rate (`ingest_lines_total`), `http_server_requests_seconds`, lock waits
  (the db logs waits over 1 s). Each update leaves a dead row version: at 500 M rows the table grows
  temporarily until autovacuum reclaims it, so check free disk (about one table size) first and keep
  autovacuum enabled; with replicas, also watch replication lag and raise the pause if it grows.

**Conventions kept.** Forward-only Flyway migrations, none edited after being applied; the roll-back
statements are an operator's emergency procedure, run with `docker compose exec db psql`, followed by a
corrective forward migration in the next release.
