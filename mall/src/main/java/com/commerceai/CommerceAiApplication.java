package com.commerceai;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 星河电商平台 Spring Boot 主启动类。
 * 启用定时任务调度（如订单超时取消、支付状态补偿与异步投递等后台任务）。
 */
@SpringBootApplication
@EnableScheduling
public class CommerceAiApplication {
    public static void main(String[] args) {
        SpringApplication.run(CommerceAiApplication.class, args);
    }
}
