package com.scenicface.gate;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class ScenicFaceGateApplication {

    public static void main(String[] args) {
        SpringApplication.run(ScenicFaceGateApplication.class, args);
    }
}
