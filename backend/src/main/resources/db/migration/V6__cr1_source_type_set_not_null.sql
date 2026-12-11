-- CR-1 step 6 (contract, part 3). SET NOT NULL uses the validated CHECK constraint as proof and does not
-- scan the table (PostgreSQL 12+): ACCESS EXCLUSIVE for milliseconds. The helper CHECK is then dropped.
SET LOCAL lock_timeout = '3s';
ALTER TABLE report ALTER COLUMN source_type SET NOT NULL;
ALTER TABLE report DROP CONSTRAINT report_source_type_nn;
UPDATE cr1_backfill_progress SET finished_at = coalesce(finished_at, now()) WHERE id = 1;
