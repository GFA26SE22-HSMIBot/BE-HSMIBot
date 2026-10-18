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
    @Test void toolWorksWithoutAnHttpServer(){
        assertThat(context).isNotInstanceOf(org.springframework.boot.web.server.context.WebServerApplicationContext.class);
        String email="cli-"+UUID.randomUUID()+"@example.com";
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("cliTest",Map.of(
            "HSMIBOT_ADMIN_ACTION","bootstrap","HSMIBOT_ADMIN_EMAIL",email,
            "HSMIBOT_ADMIN_REASON","Test operator verified ownership","HSMIBOT_ADMIN_EMAIL_VERIFIED","true",
            "HSMIBOT_ADMIN_PASSWORD","Test-secret-only-2026")));
        try{AdminTool.run(context);}finally{context.getEnvironment().getPropertySources().remove("cliTest");}
        assertThat(accounts.findByEmail(email).orElseThrow().getSystemRole()).isEqualTo(SystemRole.ADMIN);
    }
}
