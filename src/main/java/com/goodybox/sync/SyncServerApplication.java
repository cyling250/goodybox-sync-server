package com.goodybox.sync;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * GoodyBox 待办云同步服务端入口（T-132）。
 * 架构范式参考 yudao-boot-mini：controller → service(BO) → dal(DO/Mapper) → dto；
 * 对外协议 docs/protocol.md 为唯一契约（裸 JSON + HTTP 状态码）。
 */
@SpringBootApplication
@EnableScheduling
@ConfigurationPropertiesScan("com.goodybox.sync.config")
@MapperScan("com.goodybox.sync.dal.mapper")
public class SyncServerApplication {

    public static void main(String[] args) {
        SpringApplication.run(SyncServerApplication.class, args);
    }
}
