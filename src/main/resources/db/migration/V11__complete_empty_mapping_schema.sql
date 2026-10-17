-- The database was previously baselined at V8 before the mapping migration ran.
-- Complete the V8 contract only while the legacy mapping tables are empty. This
-- deliberately refuses to invent keys, frames, geometry, or map relationships.
DO $$ BEGIN
  IF EXISTS (SELECT 1 FROM map)
     OR EXISTS (SELECT 1 FROM zone)
     OR EXISTS (SELECT 1 FROM endpoint)
     OR EXISTS (SELECT 1 FROM endpoint_group)
     OR EXISTS (SELECT 1 FROM endpoint_group_member) THEN
    RAISE EXCEPTION 'Mapping migration requires review: existing configurations need explicit data conversion before V11';
  END IF;
END $$;

ALTER TABLE map ADD COLUMN IF NOT EXISTS robot_map_key varchar(255);
ALTER TABLE map ADD COLUMN IF NOT EXISTS frame_id varchar(255);
ALTER TABLE map ADD COLUMN IF NOT EXISTS origin_yaw numeric(38,18);
ALTER TABLE map ADD COLUMN IF NOT EXISTS bundle_key varchar(255);
ALTER TABLE map ALTER COLUMN resolution TYPE numeric(38,18);
ALTER TABLE map ALTER COLUMN origin_x TYPE numeric(38,18);
ALTER TABLE map ALTER COLUMN origin_y TYPE numeric(38,18);
ALTER TABLE map ALTER COLUMN house_id SET NOT NULL;
ALTER TABLE map ALTER COLUMN map_name SET NOT NULL;
ALTER TABLE map ALTER COLUMN status SET NOT NULL;
ALTER TABLE map ALTER COLUMN resolution SET NOT NULL;
ALTER TABLE map ALTER COLUMN origin_x SET NOT NULL;
ALTER TABLE map ALTER COLUMN origin_y SET NOT NULL;
ALTER TABLE map ALTER COLUMN width SET NOT NULL;
ALTER TABLE map ALTER COLUMN height SET NOT NULL;
ALTER TABLE map ALTER COLUMN robot_map_key SET NOT NULL;
ALTER TABLE map ALTER COLUMN frame_id SET NOT NULL;
ALTER TABLE map ALTER COLUMN origin_yaw SET NOT NULL;
ALTER TABLE map ALTER COLUMN bundle_key SET NOT NULL;
DO $$ BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'uq_map_house') THEN
    ALTER TABLE map ADD CONSTRAINT uq_map_house UNIQUE(house_id);
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'uq_map_bundle') THEN
    ALTER TABLE map ADD CONSTRAINT uq_map_bundle UNIQUE(bundle_key);
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'ck_map_metadata') THEN
    ALTER TABLE map ADD CONSTRAINT ck_map_metadata CHECK(status='READY' AND resolution>0 AND width>0 AND height>0 AND width::bigint*height<=25000000);
  END IF;
END $$;

ALTER TABLE zone ADD COLUMN IF NOT EXISTS zone_key varchar(255);
ALTER TABLE zone ADD COLUMN IF NOT EXISTS frame_id varchar(255);
ALTER TABLE zone ADD COLUMN IF NOT EXISTS wall_following_enabled boolean NOT NULL DEFAULT false;
ALTER TABLE zone ALTER COLUMN map_id SET NOT NULL;
ALTER TABLE zone ALTER COLUMN boundary_data SET NOT NULL;
ALTER TABLE zone ALTER COLUMN zone_key SET NOT NULL;
ALTER TABLE zone ALTER COLUMN frame_id SET NOT NULL;
DO $$ BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'uq_zone_key') THEN
    ALTER TABLE zone ADD CONSTRAINT uq_zone_key UNIQUE(map_id,zone_key);
  END IF;
END $$;

ALTER TABLE endpoint ADD COLUMN IF NOT EXISTS endpoint_key varchar(255);
ALTER TABLE endpoint ADD COLUMN IF NOT EXISTS frame_id varchar(255);
ALTER TABLE endpoint ALTER COLUMN map_id SET NOT NULL;
ALTER TABLE endpoint ALTER COLUMN position_x TYPE numeric(38,18);
ALTER TABLE endpoint ALTER COLUMN position_y TYPE numeric(38,18);
ALTER TABLE endpoint ALTER COLUMN orientation TYPE numeric(38,18);
ALTER TABLE endpoint ALTER COLUMN position_x SET NOT NULL;
ALTER TABLE endpoint ALTER COLUMN position_y SET NOT NULL;
ALTER TABLE endpoint ALTER COLUMN orientation SET NOT NULL;
ALTER TABLE endpoint ALTER COLUMN endpoint_key SET NOT NULL;
ALTER TABLE endpoint ALTER COLUMN frame_id SET NOT NULL;
DO $$ BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'uq_endpoint_key') THEN
    ALTER TABLE endpoint ADD CONSTRAINT uq_endpoint_key UNIQUE(map_id,endpoint_key);
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'uq_endpoint_scope') THEN
    ALTER TABLE endpoint ADD CONSTRAINT uq_endpoint_scope UNIQUE(map_id,endpoint_id);
  END IF;
END $$;

ALTER TABLE endpoint_group ADD COLUMN IF NOT EXISTS map_id bigint;
ALTER TABLE endpoint_group ALTER COLUMN map_id SET NOT NULL;
DO $$ BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'uq_group_scope') THEN
    ALTER TABLE endpoint_group ADD CONSTRAINT uq_group_scope UNIQUE(map_id,endpoint_group_id);
  END IF;
END $$;

ALTER TABLE endpoint_group_member ADD COLUMN IF NOT EXISTS map_id bigint;
ALTER TABLE endpoint_group_member ALTER COLUMN sequence_no SET NOT NULL;
ALTER TABLE endpoint_group_member ALTER COLUMN map_id SET NOT NULL;
DO $$ BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'ck_group_sequence') THEN
    ALTER TABLE endpoint_group_member ADD CONSTRAINT ck_group_sequence CHECK(sequence_no>=0);
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'uq_group_sequence') THEN
    ALTER TABLE endpoint_group_member ADD CONSTRAINT uq_group_sequence UNIQUE(endpoint_group_id,sequence_no);
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_group_map') THEN
    ALTER TABLE endpoint_group_member ADD CONSTRAINT fk_group_map FOREIGN KEY(map_id,endpoint_group_id) REFERENCES endpoint_group(map_id,endpoint_group_id);
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_endpoint_map') THEN
    ALTER TABLE endpoint_group_member ADD CONSTRAINT fk_endpoint_map FOREIGN KEY(map_id,endpoint_id) REFERENCES endpoint(map_id,endpoint_id);
  END IF;
END $$;
