-- Visitor expiry was unused in product UI; revoke is the only lifecycle end.
ALTER TABLE face_visitor DROP COLUMN IF EXISTS valid_until;
