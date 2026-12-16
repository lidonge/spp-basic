ALTER TABLE quantum_journal
    ADD COLUMN IF NOT EXISTS minimum_value varchar(4096),
    ADD COLUMN IF NOT EXISTS maximum_value varchar(4096);
