-- Person evidence already uses the PERSON retention policy; allow that class in PostgreSQL.
-- Keep every class permitted by V50 so existing media rows remain valid.
ALTER TABLE media DROP CONSTRAINT ck_media_retention_class;
ALTER TABLE media ADD CONSTRAINT ck_media_retention_class CHECK (
    retention_class IS NULL OR
    retention_class IN ('KNOWN','UNKNOWN','UNVERIFIED','FIRE','MOTION','PERSON')
);
