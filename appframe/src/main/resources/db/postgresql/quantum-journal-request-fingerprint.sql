ALTER TABLE quantum_journal
    ADD COLUMN IF NOT EXISTS request_fingerprint varchar(67);
