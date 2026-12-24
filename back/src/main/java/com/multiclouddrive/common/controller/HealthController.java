package com.multiclouddrive.common.controller;

import com.multiclouddrive.common.api.ApiResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;

/**
 * 服务与数据库连通性健康探活接口
 */
@Slf4j
@RestController
@RequestMapping("/api/v1/health")
@RequiredArgsConstructor
public class HealthController {

    private static final String SERVICE_NAME = "MultiCloudDrive";
    private static final String SERVICE_VERSION = "0.1.0-SNAPSHOT";

    private final JdbcTemplate jdbcTemplate;

    @GetMapping
    public ResponseEntity<ApiResponse<HealthStatus>> checkHealth() {
        try {
            Integer result = jdbcTemplate.queryForObject("SELECT 1", Integer.class);
            if (result != null && result == 1) {
                HealthStatus payload = new HealthStatus("UP", "UP", SERVICE_NAME, SERVICE_VERSION);
                return ResponseEntity.ok(ApiResponse.ok(payload));
            }
        } catch (DataAccessException ex) {
            log.warn("数据库健康探活失败: {}", ex.getMessage());
        }
        HealthStatus degraded = new HealthStatus("DEGRADED", "DOWN", SERVICE_NAME, SERVICE_VERSION);
        return ResponseEntity
                .status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(new ApiResponse<>(HttpStatus.SERVICE_UNAVAILABLE.value(), "数据库连接不可用", degraded, Instant.now()));
    }

    public record HealthStatus(
            String status,
            String database,
            String service,
            String version
    ) {
    }
}
