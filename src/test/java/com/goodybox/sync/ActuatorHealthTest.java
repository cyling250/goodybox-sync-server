package com.goodybox.sync;

import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * actuator 健康检查：/actuator/health 无需 token（AuthInterceptor 只拦 /api/v1/**），
 * 返回 200 + UP；其余端点未暴露（404），不可枚举。
 */
public class ActuatorHealthTest extends AbstractApiTest {

    @Test
    public void healthEndpointReportsUp() {
        ResponseEntity<String> r = http.getForEntity("/actuator/health", String.class);
        assertEquals(200, r.getStatusCode().value());
        assertTrue(r.getBody().contains("\"status\":\"UP\""), "body 应含 status UP: " + r.getBody());

        // 只暴露 health：其他 actuator 端点不对外
        ResponseEntity<String> other = http.getForEntity("/actuator/env", String.class);
        assertFalse(other.getStatusCode().is2xxSuccessful(), "/actuator/env 不应暴露");
    }
}
