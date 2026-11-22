CREATE TABLE alert_evidence (
    alert_id BIGINT NOT NULL,
    media_id BIGINT NOT NULL,
    evidence_role VARCHAR(32) NOT NULL DEFAULT 'PRIMARY',
    sort_order INT NOT NULL DEFAULT 0,
    created_at TIMESTAMP(6) WITHOUT TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,

    CONSTRAINT pk_alert_evidence PRIMARY KEY (alert_id, media_id),
    CONSTRAINT fk_alert_evidence_alert FOREIGN KEY (alert_id)
        REFERENCES alert(alert_id) ON DELETE CASCADE,
    CONSTRAINT fk_alert_evidence_media FOREIGN KEY (media_id)
        REFERENCES media(media_id) ON DELETE RESTRICT
);

CREATE INDEX idx_alert_evidence_media ON alert_evidence(media_id);
CREATE INDEX idx_alert_evidence_alert_order ON alert_evidence(alert_id, sort_order ASC);
