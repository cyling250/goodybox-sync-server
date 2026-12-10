package com.goodybox.sync.common;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.util.Map;

/**
 * 全局异常收口（协议 §1 错误契约）：ApiException 按码直发；JSON 解析失败 400；
 * 未知端点/路径 404（Spring 6.1 起未匹配路径抛 NoResourceFoundException）；
 * 方法不匹配 405（容器标准行为，客户端按非 2xx 处理）；其余 500。
 * 响应统一 {"error": "<描述>"}。
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(ApiException.class)
    public ResponseEntity<Map<String, String>> onApiException(ApiException e) {
        return ResponseEntity.status(e.getStatus())
                .body(Map.of("error", e.getMessage() == null ? "请求失败" : e.getMessage()));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Map<String, String>> onUnreadable(HttpMessageNotReadableException e) {
        return ResponseEntity.badRequest().body(Map.of("error", "请求体不是合法 JSON"));
    }

    /** @Valid 校验失败 → 400（取首个字段文案） */
    @ExceptionHandler(org.springframework.web.bind.MethodArgumentNotValidException.class)
    public ResponseEntity<Map<String, String>> onValidation(
            org.springframework.web.bind.MethodArgumentNotValidException e) {
        String msg = e.getBindingResult().getFieldErrors().stream().findFirst()
                .map(f -> f.getField() + " " + f.getDefaultMessage())
                .orElse("参数非法");
        return ResponseEntity.badRequest().body(Map.of("error", msg));
    }

    /** 查询参数类型不匹配（cursor=abc 等）→ 400 */
    @ExceptionHandler(org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class)
    public ResponseEntity<Map<String, String>> onTypeMismatch(
            org.springframework.web.method.annotation.MethodArgumentTypeMismatchException e) {
        return ResponseEntity.badRequest().body(Map.of("error", "参数类型非法"));
    }

    @ExceptionHandler({NoHandlerFoundException.class, NoResourceFoundException.class})
    public ResponseEntity<Map<String, String>> onNoRoute(Exception e) {
        return ResponseEntity.status(404).body(Map.of("error", "未知端点"));
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<Map<String, String>> onMethodNotSupported(HttpRequestMethodNotSupportedException e) {
        return ResponseEntity.status(405).body(Map.of("error", "方法不支持"));
    }

    /** 唯一约束兜底：取号竞态残余/并发注册撞唯一键，落协议 400 错误契约而非 500 */
    @ExceptionHandler(org.springframework.dao.DuplicateKeyException.class)
    public ResponseEntity<Map<String, String>> onDuplicateKey(
            org.springframework.dao.DuplicateKeyException e) {
        return ResponseEntity.badRequest().body(Map.of("error", "数据冲突，请重试"));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String, String>> onOther(Exception e) {
        log.error("handler_error: {}", e.toString(), e);
        return ResponseEntity.internalServerError().body(Map.of("error", ErrorMessages.INTERNAL));
    }
}
