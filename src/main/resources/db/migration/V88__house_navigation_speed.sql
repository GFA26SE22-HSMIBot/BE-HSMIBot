-- House-scoped mission navigation speeds. Missing row means the current defaults.
CREATE TABLE house_navigation_speed (
    house_id bigint PRIMARY KEY REFERENCES house(house_id),
    normal_max_linear double precision NOT NULL,
    normal_max_angular double precision NOT NULL,
    restricted_max_linear double precision NOT NULL,
    restricted_max_angular double precision NOT NULL,
    updated_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT ck_house_nav_normal_linear CHECK (normal_max_linear BETWEEN 0.05 AND 0.25),
    CONSTRAINT ck_house_nav_normal_angular CHECK (normal_max_angular BETWEEN 0.10 AND 0.50),
    CONSTRAINT ck_house_nav_restricted_linear CHECK (restricted_max_linear BETWEEN 0.05 AND 0.25),
    CONSTRAINT ck_house_nav_restricted_angular CHECK (restricted_max_angular BETWEEN 0.10 AND 0.50),
    CONSTRAINT ck_house_nav_restricted_le_normal_linear CHECK (restricted_max_linear <= normal_max_linear),
    CONSTRAINT ck_house_nav_restricted_le_normal_angular CHECK (restricted_max_angular <= normal_max_angular)
);
