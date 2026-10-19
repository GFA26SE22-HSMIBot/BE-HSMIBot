package com.hsmibot;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class HsmibotApplication {
    public static void main(String[] args) {
        SpringApplication.run(HsmibotApplication.class, args);
    }
}
