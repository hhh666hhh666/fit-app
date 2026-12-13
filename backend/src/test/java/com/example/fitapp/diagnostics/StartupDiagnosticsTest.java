package com.example.fitapp.diagnostics;

import com.example.fitapp.FitAppApplication;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class StartupDiagnosticsTest {
    @TempDir Path temp;

    // 在单独 JVM 验证早于日志初始化的失败，避免替换测试进程的标准输出。
    @ParameterizedTest
    @CsvSource({
            "--server.port=canary-invalid-port,CONFIG_BIND",
            "--spring.config.additional-location=classpath:/canary-absent.yml,CONFIG_MISSING"
    })
    void reportsStartupFailureWithoutRawConfig(String argument, String reason) throws Exception {
        Path output = temp.resolve("console.txt");
        var builder = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                FitAppApplication.class.getName(), argument);
        // Windows 命令行长度有限。通过环境传递 Maven 测试类路径。
        builder.environment().put("CLASSPATH", System.getProperty("surefire.test.class.path",
                System.getProperty("java.class.path")));
        builder.environment().put("FITAPP_SAFE_LOG", "true");
        builder.environment().put("FITAPP_DIAGNOSTICS_ENABLED", "false");
        Process process = builder.redirectErrorStream(true).redirectOutput(output.toFile()).start();
        try {
            assertTrue(process.waitFor(40, TimeUnit.SECONDS));
            assertNotEquals(0, process.exitValue());
            String text = Files.readString(output);
            assertFalse(text.contains("canary-"));
            assertTrue(text.contains("\"reason\":\"" + reason + "\""));
            assertTrue(text.contains("\"reason\":\"START_FAILED\""));
            assertFalse(text.contains("\"reason\":\"READY\""));
        } finally {
            process.destroyForcibly();
        }
    }
}
