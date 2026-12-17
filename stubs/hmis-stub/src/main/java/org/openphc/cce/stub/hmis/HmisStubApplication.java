package org.openphc.cce.stub.hmis;

import java.time.Clock;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.context.annotation.Bean;

/**
 * hmis-stub: a facility's HMIS in the demonstration (requirements.md section 3). It sends scripted
 * Beckn traffic through its ONIX, records what its ONIX routes to it, and answers flags.
 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class HmisStubApplication {

    public static void main(String[] args) {
        SpringApplication.run(HmisStubApplication.class, args);
    }

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }
}
