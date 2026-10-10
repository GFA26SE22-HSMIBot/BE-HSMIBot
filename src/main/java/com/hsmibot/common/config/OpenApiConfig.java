package com.hsmibot.common.config;

import io.swagger.v3.oas.models.*;
import io.swagger.v3.oas.models.info.*;
import io.swagger.v3.oas.models.security.*;
import org.springframework.context.annotation.*;

@Configuration
public class OpenApiConfig {
    @Bean OpenAPI openAPI() {
        return new OpenAPI().info(new Info().title("HSMIBot Backend API")
            .version("v1").description("Tài liệu API của dự án HSMIBot.")
            .contact(new Contact().name("HSMIBot Development Team")))
            .components(new Components().addSecuritySchemes("bearerAuth", new SecurityScheme()
                .type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT")
                .description("Dán data.accessToken trả về từ Login; không thêm tiền tố Bearer.")))
            .addSecurityItem(new SecurityRequirement().addList("bearerAuth"));
    }
}
