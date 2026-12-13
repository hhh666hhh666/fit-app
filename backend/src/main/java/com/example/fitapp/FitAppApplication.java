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
        // 新版自行加载随 JAR 交付的配置。旧镜像忽略专用开关，仍能用当前编排启动。
        boolean safe = Boolean.parseBoolean(System.getenv("FITAPP_SAFE_LOG"));
        if (safe) {
            SafeLog.bootstrap();
            System.setProperty("logging.config", "classpath:logback-safe.xml");
        }
        try {
            SpringApplication.run(FitAppApplication.class, args);
            if (safe) SafeLog.started();
        } catch (RuntimeException | Error failure) {
            if (safe) SafeLog.failed(failure);
            throw failure;
        }
    }
}
