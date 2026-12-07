package com.universal.messenger;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * Messagi API: a modular monolith. Each top-level package below this one is an
 * application module (verified by Spring Modulith in {@code ModularityTests}).
 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class MessengerApplication {

    public static void main(String[] args) {
        SpringApplication.run(MessengerApplication.class, args);
    }
}
