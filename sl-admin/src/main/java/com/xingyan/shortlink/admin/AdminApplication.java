package com.xingyan.shortlink.admin;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

// 数据源经 ShardingSphere driver（spring.datasource.url=jdbc:shardingsphere:classpath:sharding.yaml）。
@SpringBootApplication
// 全局调度开关放在启动类：@Scheduled 任务不依赖任何业务类的注解，某个任务类增删不会影响其余任务。
@EnableScheduling
public class AdminApplication {

    public static void main(String[] args) {
        SpringApplication.run(AdminApplication.class, args);
    }
}
