CREATE TABLE IF NOT EXISTS web_push_subscription (
    subscription_id bigserial PRIMARY KEY,
    account_id bigint NOT NULL REFERENCES account(account_id),
    endpoint text NOT NULL,
    p256dh_key text NOT NULL,
    auth_key text NOT NULL,
    enabled boolean NOT NULL DEFAULT true,
    created_at timestamp(6) without time zone NOT NULL DEFAULT current_timestamp,
    last_seen_at timestamp(6) without time zone NOT NULL DEFAULT current_timestamp
);
CREATE UNIQUE INDEX IF NOT EXISTS ux_web_push_subscription_endpoint ON web_push_subscription(endpoint);
CREATE INDEX IF NOT EXISTS ix_web_push_subscription_account ON web_push_subscription(account_id, enabled);

CREATE TABLE IF NOT EXISTS push_delivery (
    delivery_id bigserial PRIMARY KEY,
    alert_recipient_id bigint NOT NULL REFERENCES alert_recipient(alert_recipient_id),
    subscription_id bigint NOT NULL REFERENCES web_push_subscription(subscription_id),
    dedupe_key varchar(300) NOT NULL,
    payload text NOT NULL,
    status varchar(32) NOT NULL DEFAULT 'PENDING',
    attempts integer NOT NULL DEFAULT 0,
    next_attempt_at timestamp(6) without time zone NOT NULL DEFAULT current_timestamp,
    sent_at timestamp(6) without time zone,
    last_error varchar(2000),
    created_at timestamp(6) without time zone NOT NULL DEFAULT current_timestamp
);
CREATE UNIQUE INDEX IF NOT EXISTS ux_push_delivery_dedupe ON push_delivery(dedupe_key);
CREATE INDEX IF NOT EXISTS ix_push_delivery_pending ON push_delivery(status, next_attempt_at);
