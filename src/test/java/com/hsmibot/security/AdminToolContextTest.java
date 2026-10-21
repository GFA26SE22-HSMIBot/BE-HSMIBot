package com.hsmibot.security;

import com.hsmibot.account.entity.SystemRole;
import com.hsmibot.account.repository.AccountRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.core.env.MapPropertySource;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.NONE,
    properties="spring.datasource.url=jdbc:h2:mem:admin_tool;MODE=PostgreSQL;DB_CLOSE_DELAY=-1")
@ActiveProfiles("test")
class AdminToolContextTest {
    @Autowired ConfigurableApplicationContext context;
    @Autowired AccountRepository accounts;
    @Test void legacyToolCannotCreateAdmins() {
        assertThatThrownBy(() -> AdminTool.run(context)).isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("Admin CLI disabled");
    }
}
