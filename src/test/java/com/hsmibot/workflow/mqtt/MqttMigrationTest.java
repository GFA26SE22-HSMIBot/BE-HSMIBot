package com.hsmibot.workflow.mqtt;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import java.sql.DriverManager;
import static org.assertj.core.api.Assertions.*;

class MqttMigrationTest {
    @Test void additiveV43PreservesHttpRowsDefaultsAndConstrainsTransport() throws Exception {
        try(var c=DriverManager.getConnection("jdbc:h2:mem:mqtt_migration;MODE=PostgreSQL","sa","");var s=c.createStatement()) {
            s.execute("CREATE TABLE robot(robot_id bigint primary key)");
            s.execute("CREATE TABLE step_run(step_run_id bigint primary key)");
            ScriptUtils.executeSqlScript(c,new ClassPathResource("db/migration/V19__robot_gateway_command_queue.sql"));
            s.execute("INSERT INTO robot VALUES(7)");s.execute("INSERT INTO step_run VALUES(8)");
            s.execute("INSERT INTO gateway_command(robot_id,step_run_id,command_key,action,payload,status,expires_at,created_at) VALUES(7,8,'old-http','WAIT','{}','QUEUED',current_timestamp,current_timestamp)");
            ScriptUtils.executeSqlScript(c,new ClassPathResource("db/migration/V43__gateway_mqtt_transport_after_repair.sql"));
            try(var row=s.executeQuery("SELECT transport,command_key FROM gateway_command")){assertThat(row.next()).isTrue();assertThat(row.getString(1)).isEqualTo("HTTP");assertThat(row.getString(2)).isEqualTo("old-http");}
            assertThatThrownBy(()->s.execute("UPDATE gateway_command SET transport='WSS'")).isInstanceOf(java.sql.SQLException.class);
            s.execute("UPDATE gateway_command SET transport='MQTT'");
        }
    }
}
