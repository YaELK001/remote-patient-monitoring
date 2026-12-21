package dev.rpm;

import java.time.Clock;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

@SpringBootApplication
public class RpmApplication {
    public static void main(String[] args) {
        var application = SpringApplication.run(RpmApplication.class, args);
        if (application.getEnvironment().matchesProfiles("demo")) {
            application.close();
        }
    }

    @Bean
    Clock clock() {
        return Clock.tickMillis(java.time.ZoneOffset.UTC);
    }
}
