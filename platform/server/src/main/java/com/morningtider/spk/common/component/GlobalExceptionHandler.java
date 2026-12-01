package com.morningtider.spk.common.component;

import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/**
 * 统一处理业务异常、Spring MVC 请求异常和未预期的系统异常。
 */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

    /**
     * 使用业务层提供的错误码和提示。
     *
     * @param exception 包含业务错误码及公开提示的异常
     * @return 保留业务 HTTP 状态的失败响应
     */
    // prettier-ignore
    @ExceptionHandler(ServiceException.class)
    public ResponseEntity<Result<Void>> handleServiceException(ServiceException exception) {
        return ResponseEntity.status(exception.getStatus()).body(
            ResultUtils.failure(
                exception.getErrorCode(),
                exception.getMessage()
            )
        );
    }

    /**
     * 返回 Controller 方法权限校验失败的响应。
     *
     * @return HTTP 403 失败响应
     */
    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<Result<Void>> handleAccessDenied() {
        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(
            ResultUtils.failure(
                PlatformErrorCode.ACCESS_DENIED.getCode(),
                PlatformErrorCode.ACCESS_DENIED.getMessage()
            )
        );
    }

    /**
     * 保留 MVC 的状态码和响应头，例如 405 响应的 Allow。
     *
     * @param exception Spring MVC 处理的请求异常
     * @param body 原有错误响应体
     * @param headers 需要保留的响应头
     * @param status 原有 HTTP 状态
     * @param request 当前请求
     * @return 统一错误响应，响应已提交时返回 null
     */
    // prettier-ignore
    @Override
    protected ResponseEntity<Object> handleExceptionInternal(Exception exception
            , Object body
            , HttpHeaders headers
            , HttpStatusCode status
            , WebRequest request) {
        HttpStatus knownStatus = HttpStatus.resolve(status.value());
        String message = status.is5xxServerError()
            ? "服务器内部错误"
            : knownStatus == null
              ? "请求失败"
              : knownStatus.getReasonPhrase();
        return super.handleExceptionInternal(
            exception,
            ResultUtils.failure(Integer.toString(status.value()), message),
            headers,
            status,
            request
        );
    }

    /**
     * 记录异常类型和来源，给调用方返回通用错误。
     *
     * @param exception 未预期的异常
     * @param request 当前 HTTP 请求
     * @return HTTP 500 失败响应
     */
    // prettier-ignore
    @ExceptionHandler(Exception.class)
    public ResponseEntity<Result<Void>> handleUnexpectedException(Exception exception
            , HttpServletRequest request) {
        log.error(
            "处理 {} 请求失败，异常类型 {}，堆栈 {}",
            request.getMethod(),
            exception.getClass().getName(),
            exception.getStackTrace()
        );
        return ResponseEntity.internalServerError().body(
            ResultUtils.failure(PlatformErrorCode.INTERNAL_ERROR.getCode(), PlatformErrorCode.INTERNAL_ERROR.getMessage())
        );
    }
}
