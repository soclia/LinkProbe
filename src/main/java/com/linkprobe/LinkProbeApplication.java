package com.linkprobe;

import com.linkprobe.config.ProbeProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.EnableScheduling;

/** 服务入口：启动 HTTP 接口，并启用后台任务的定时领取与租约恢复。 */
@SpringBootApplication
@EnableScheduling
@EnableConfigurationProperties(ProbeProperties.class)
public class LinkProbeApplication {
    public static void main(String[] args) {
        SpringApplication.run(LinkProbeApplication.class, args);
    }
}
