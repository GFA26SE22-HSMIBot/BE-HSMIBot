package com.hsmibot.workflow.mqtt;

import org.springframework.stereotype.Component;
import javax.sql.DataSource;
import java.sql.Connection;

/** One dedicated PostgreSQL session owns the attended FULL publisher, never auto-reacquired. */
@Component
public class NavigationOwnership {
    private final DataSource data;
    public NavigationOwnership(DataSource data) { this.data = data; }
    public Connection acquire() {
        Connection c = null;
        try {
            c = data.getConnection();
            if (!"PostgreSQL".equals(c.getMetaData().getDatabaseProductName())) throw MqttContract.invalid();
            try (var s = c.prepareStatement("select pg_try_advisory_lock(19785001742897476)")) {
                s.setQueryTimeout(1);
                try (var r = s.executeQuery()) {
                    if (!r.next() || !r.getBoolean(1)) throw MqttContract.invalid();
                }
            }
            return c;
        } catch (Exception e) {
            release(c);
            throw new com.hsmibot.common.api.ApiException(org.springframework.http.HttpStatus.CONFLICT,
                    "NAVIGATION_OWNER_UNAVAILABLE", "Không lấy được quyền điều khiển PostgreSQL độc quyền.");
        }
    }
    public boolean healthy(Connection c) {
        try { return c != null && c.isValid(1); } catch (Exception e) { return false; }
    }
    public void release(Connection c) {
        if (c == null) return;
        // Hikari close returns a session to its pool, so explicitly unlock before returning it.
        try (var s = c.prepareStatement("select pg_advisory_unlock(19785001742897476)")) {
            s.setQueryTimeout(1); s.execute();
        } catch (Exception e) {
            try { c.abort(Runnable::run); } catch (Exception ignored) { }
        } finally { try { c.close(); } catch (Exception ignored) { } }
    }
}
