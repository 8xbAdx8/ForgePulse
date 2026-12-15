package com.forgepulse;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@MapperScan("com.forgepulse.mapper")
@ConfigurationPropertiesScan
public class ForgePulseApplication {

    public static void main(String[] args) {
        SpringApplication.run(ForgePulseApplication.class, args);
    }
}
