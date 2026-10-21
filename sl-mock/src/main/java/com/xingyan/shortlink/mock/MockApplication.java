package com.xingyan.shortlink.mock;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * mock 宣发平台入口，扮演外部系统：不经网关、独占 xsl_mock 库，仅接内网归因回传。
 * 校验和与幂等在这里真实生效，否则对账链路无验证意义。
 */
@SpringBootApplication
public class MockApplication {

    public static void main(String[] args) {
        SpringApplication.run(MockApplication.class, args);
    }
}
