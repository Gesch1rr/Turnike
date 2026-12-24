package com.bilet.fakepsp;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class FakePspApplication {

    public static void main(String[] args) {
        SpringApplication.run(FakePspApplication.class, args);
    }
}
