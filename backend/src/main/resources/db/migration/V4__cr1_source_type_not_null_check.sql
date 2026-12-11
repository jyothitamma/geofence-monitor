-- CR-1 step 4 (contract, part 1). Run only after the backfill job reports "finished".
-- Adds the NOT NULL rule as a CHECK constraint, NOT VALID: new rows are checked at once, existing
-- rows are not scanned. ACCESS EXCLUSIVE for milliseconds; gives up after 3 s instead of queueing.
SET LOCAL lock_timeout = '3s';
ALTER TABLE report ADD CONSTRAINT report_source_type_nn CHECK (source_type IS NOT NULL) NOT VALID;
