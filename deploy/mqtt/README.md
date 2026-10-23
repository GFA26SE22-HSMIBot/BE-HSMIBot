# Raspberry Pi 5 broker preparation — templates only

The [Robot Gateway contract](../../docs/robot-gateway-mqtt-v1.md) is canonical for topics and behavior.
These examples target a dedicated MQTT 5 Mosquitto container. Nothing here starts automatically.
No image was pulled, no container/broker started, and no live Backend/ROS/hardware was started by C4.1.

Before a separately approved start:

1. Choose an approved `eclipse-mosquitto` image tag/digest that supports the Pi's `linux/arm64`; set
   `MOSQUITTO_IMAGE` externally. The template intentionally has no moving `latest` fallback.
2. Prepare external absolute `MOSQUITTO_CONFIG_DIR` and `MOSQUITTO_DATA_DIR`. Copy `mosquitto.conf.example`
   as `mosquitto.conf` and `acl.example` as `acl` into the config directory. Create `tls/server.crt` and
   `tls/server.key` there, with a trusted certificate SAN matching the broker URI used by laptops/Gateway.
   The process runs as UID:GID 1883:1883; make its data directory writable and mounted config/key/password
   files readable by that UID, without making private keys/password files world-readable. Verify the selected
   image supports that UID and its entrypoint does not require root. No privileged mode or host networking.
3. Create a password file outside Git using an installed `mosquitto_passwd` (interactive input, no password
   on the command line):

   ```sh
   mosquitto_passwd -c /absolute/config/passwords hsmibot-backend-active
   mosquitto_passwd /absolute/config/passwords hsmibot-robot
   ```

   `-c` is only for the initial file; never use it to rotate a user in an existing file. Do not give the
   Backend credential to all developers. Only the active laptop holds it. Rotate and disconnect the old
   authenticated session at handover. Do not grant other users command write rights.
4. Set `MQTT_BIND_ADDRESS` to the Pi's selected LAN interface address, not an unrestricted default.
   Only TLS port 8883 is exposed; no plaintext 1883 or WebSocket listener. The broker configuration disables
   retain, caps QoS at 1, persists sessions and uses username-based ACLs and username-derived session IDs.
   This adds a single-session guard to credential/ACL authority; client IDs alone never authorize commands.
5. Validate the rendered template after setting external variables (`docker compose -f compose.example.yaml config`).
   This is a read-only configuration check. Start with `docker compose -f compose.example.yaml up -d` only
   after explicit approval. MQTT must remain disabled on Backend until the TLS, credential, inverse ACL,
   second-principal rejection and reconnect checks in the contract pass on the actual broker.

The root filesystem is read-only, all Linux capabilities are dropped, `no-new-privileges` is set,
and only the data bind mount is persistent/writable. There is no Docker socket mount or auto-restart.
TLS client authentication can be added via a reviewed mTLS configuration; the example uses server TLS
plus separate MQTT passwords. Publish permission on the exact command topic belongs to one authenticated
Backend principal. A shared password can still cause a connection takeover/reconnect race, so operational
exclusive credential handover is required; there is no Backend distributed publisher lease in C4.1.

Authoritative option semantics: [Mosquitto configuration](https://mosquitto.org/man/mosquitto-conf-5.html)
and [official container instructions](https://github.com/eclipse-mosquitto/mosquitto/blob/master/docker/generic/README.md).
