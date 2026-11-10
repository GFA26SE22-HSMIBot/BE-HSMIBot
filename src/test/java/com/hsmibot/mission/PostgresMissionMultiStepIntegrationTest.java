package com.hsmibot.mission;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.test.context.*;
import static org.assertj.core.api.Assertions.*;

/** Opt-in PostgreSQL run of MissionMultiStepIntegrationTest: full Flyway chain and V45/V62 triggers in a unique schema, dropped afterwards. */
@ActiveProfiles(value = "postgres-test", inheritProfiles = false)
@EnabledIfEnvironmentVariable(named = "PG_AUTH_TEST_URL", matches = ".+")
class PostgresMissionMultiStepIntegrationTest extends MissionMultiStepIntegrationTest {
    private static final String SCHEMA = com.hsmibot.support.PostgresTestSchema.name("multistep_test");
    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) throws java.sql.SQLException {
        com.hsmibot.support.PostgresTestSchema.register(properties, SCHEMA);
    }
    @AfterAll
    static void cleanup() throws java.sql.SQLException { com.hsmibot.support.PostgresTestSchema.drop(SCHEMA); }

    /** The media ledger tables exist through Flyway here; the H2 fixture only creates them on H2. */
    @BeforeEach void mediaLedgerReady() {
        ledgerJdbc.update("insert into media_quota_account(account_id,max_bytes,published_bytes,reserved_bytes,updated_at) "
            + "values ('vps',5368709120,0,0,localtimestamp) on conflict (account_id) do nothing");
        ledgerReadiness.markReady();
    }

    @Test void v62LetsTheDeadlineMoveOnlyForwardAndNeverAfterAck() {
        var id = started(longMove("Đi A"));
        var c = last(id).getCommandId();
        assertThatThrownBy(() -> ledgerJdbc.update("update gateway_command set expires_at=expires_at-interval '1 second' where command_id=?", c))
            .hasMessageContaining("deadline are immutable");
        assertThat(ledgerJdbc.update("update gateway_command set expires_at=expires_at+interval '30 seconds' where command_id=?", c)).isEqualTo(1);
        assertThatThrownBy(() -> ledgerJdbc.update("update gateway_command set payload='{}' where command_id=?", c))
            .hasMessageContaining("deadline are immutable");
        ledgerJdbc.update("update gateway_command set status='ACKED',acked_at=localtimestamp where command_id=?", c);
        assertThatThrownBy(() -> ledgerJdbc.update("update gateway_command set expires_at=expires_at+interval '1 second' where command_id=?", c))
            .hasMessageContaining("deadline are immutable");
    }
}
