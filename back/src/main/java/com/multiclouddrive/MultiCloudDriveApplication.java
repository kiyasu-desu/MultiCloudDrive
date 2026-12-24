package com.multiclouddrive;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * 异构云存储聚合平台启动入口。
 *
 * <p>后续阶段将在现有包结构下按需增量扩展 {@code /api/v1/watch/**}、
 * {@code /api/v1/ai/**} 与 {@code /dav/**} 等路由前缀。
 */
@SpringBootApplication
@MapperScan("com.multiclouddrive.**.mapper")
@ConfigurationPropertiesScan("com.multiclouddrive.config")
public class MultiCloudDriveApplication {

    public static void main(String[] args) {
        SpringApplication.run(MultiCloudDriveApplication.class, args);
    }
}
