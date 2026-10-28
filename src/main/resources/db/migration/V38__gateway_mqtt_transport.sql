-- Reuse the committed gateway command queue as the MQTT outbox.
-- Existing commands retain HTTP ownership, even when MQTT is enabled later.
ALTER TABLE gateway_command ADD COLUMN transport varchar(16) NOT NULL DEFAULT 'HTTP';
ALTER TABLE gateway_command ADD CONSTRAINT ck_gateway_command_transport CHECK (transport IN ('HTTP','MQTT'));
CREATE INDEX ix_gateway_command_transport ON gateway_command(transport,status,command_id);
