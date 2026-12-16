package com.goodybox.sync.common;

import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * GlobalExceptionHandler 直调纯单测（无 Spring 上下文）：
 * ApiException 携带 null message 时的兜底文案分支（协议 §1 错误契约不空转）。
 */
class GlobalExceptionHandlerTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    /** ApiException(404, null)：状态码照发，文案落兜底"请求失败" */
    @Test
    void apiException_nullMessage_fallsBackToGenericText() {
        ResponseEntity<Map<String, String>> r = handler.onApiException(ApiException.notFound(null));
        assertThat(r.getStatusCode().value()).isEqualTo(404);
        assertThat(r.getBody()).containsEntry("error", "请求失败");
    }
}
