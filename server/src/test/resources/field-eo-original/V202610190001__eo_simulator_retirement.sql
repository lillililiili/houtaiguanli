-- Administrative closure of an offline replay simulator task, never a successful stop receipt.
ALTER TABLE eo_tracking_task ADD COLUMN retired_unconfirmed_at BIGINT;
