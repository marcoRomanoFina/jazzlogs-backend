-- A log number is a number, and names one log: stored as text, "10" sorted
-- before "2", and nothing stopped two logs from sharing one. Every existing
-- value was checked to be a whole number, with no repeats, before writing this.
ALTER TABLE track_editorials
    ALTER COLUMN log_number TYPE integer USING log_number::integer;
ALTER TABLE track_editorials
    ADD CONSTRAINT uk_track_editorials_log_number UNIQUE (log_number);
ALTER TABLE track_editorials
    ADD CONSTRAINT ck_track_editorials_log_number_positive CHECK (log_number > 0);
