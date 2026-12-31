package com.morningtider.spk;

import com.morningtider.spk.platform.component.PlatformProxyMonitor;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * SPK 平台的 Spring Boot 启动入口。
 */
@SpringBootApplication
public class PlatformApplication {

    /**
     * 初始化默认数据目录并启动平台。
     *
     * @param args Spring Boot 启动参数
     * @throws IOException 无法创建默认数据目录时抛出
     */
    public static void main(String[] args) throws IOException {
        Files.createDirectories(Path.of("data"));
        // 离线演练和测试上下文不经正式启动入口，不创建联网巡检任务。
        SpringApplication.run(PlatformApplication.class, args)
            .getBean(PlatformProxyMonitor.class)
            .start();
    }
}
