ALTER TABLE staff_accounts
    ADD COLUMN session_epoch INT NOT NULL DEFAULT 0 AFTER enabled;
