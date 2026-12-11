-- CR-1 step 5 (contract, part 2). Proves both constraints for every existing row.
-- VALIDATE CONSTRAINT scans the table but takes only SHARE UPDATE EXCLUSIVE: reads and writes go on.
-- At 500 million rows the scan takes minutes (see docs/CR-1.md). If any row is still NULL (backfill
-- not finished) it fails, nothing changes, and the step can be repeated after the backfill.
SET LOCAL lock_timeout = '3s';
ALTER TABLE report VALIDATE CONSTRAINT report_source_type_nn;
ALTER TABLE report VALIDATE CONSTRAINT report_source_type_ck;
