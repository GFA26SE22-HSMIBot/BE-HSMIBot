-- The existing database was created before Flyway history was initialized.
-- Complete the verified V6 column without rewriting or deleting existing data.
ALTER TABLE away_mode
    ADD COLUMN IF NOT EXISTS timezone varchar(255) NOT NULL DEFAULT 'Asia/Ho_Chi_Minh';
