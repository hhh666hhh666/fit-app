package com.example.fitapp;

import com.example.fitapp.diagnostics.SafeLog;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@MapperScan("com.example.fitapp.**.mapper")
@EnableScheduling
public class FitAppApplication {

    public static void main(String[] args) {
        boolean safe = "classpath:logback-safe.xml".equals(System.getenv("LOGGING_CONFIG"));
        if (safe) SafeLog.bootstrap();
        try {
            SpringApplication.run(FitAppApplication.class, args);
            if (safe) SafeLog.started();
        } catch (RuntimeException | Error failure) {
            if (safe) SafeLog.failed();
            throw failure;
        }
    }
}
