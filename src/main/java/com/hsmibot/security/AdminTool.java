package com.hsmibot.security;

/** Admin credentials now belong exclusively to startup configuration. */
public final class AdminTool {
    private AdminTool() {}
    static void run(org.springframework.context.ConfigurableApplicationContext context) { main(new String[0]); }
    public static void main(String[] args) {
        throw new IllegalStateException("Admin CLI disabled. Configure HSMIBOT_ADMIN_EMAIL and HSMIBOT_ADMIN_PASSWORD and start the application.");
    }
}
