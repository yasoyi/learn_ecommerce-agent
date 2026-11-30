package com.demo.logistics;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class LogisticsAgentApplication {

    public static void main(String[] args) {
        SpringApplication.run(LogisticsAgentApplication.class, args);
    }
}
