package com.hsmibot.common.api;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.*;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.*;
import java.util.LinkedHashMap;

@RestControllerAdvice
public class GlobalExceptionHandler {
    @ExceptionHandler(ApiException.class)
    ResponseEntity<ApiError> handle(ApiException e) {
        return ResponseEntity.status(e.status()).body(new ApiError(e.code(), e.getMessage(), e.fieldErrors()));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<ApiError> validation(MethodArgumentNotValidException e) {
        var fields = new LinkedHashMap<String, String>();
        e.getBindingResult().getFieldErrors().forEach(f -> fields.putIfAbsent(f.getField(), f.getDefaultMessage()));
        return ResponseEntity.badRequest().body(new ApiError("VALIDATION_FAILED", "Thông tin không hợp lệ.", fields));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<ApiError> malformed(HttpMessageNotReadableException e) {
        return ResponseEntity.badRequest().body(new ApiError("INVALID_REQUEST", "Nội dung yêu cầu không hợp lệ."));
    }

    @ExceptionHandler(org.springframework.orm.ObjectOptimisticLockingFailureException.class)
    ResponseEntity<ApiError> stale(Exception e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new ApiError("REVISION_CONFLICT", "Dữ liệu đã thay đổi; vui lòng tải lại."));
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    ResponseEntity<ApiError> conflict(DataIntegrityViolationException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
            .body(new ApiError("DATA_CONFLICT", "Thông tin đã tồn tại hoặc không đáp ứng ràng buộc dữ liệu."));
    }

    @ExceptionHandler(org.springframework.web.multipart.MaxUploadSizeExceededException.class)
    ResponseEntity<ApiError> tooLarge(Exception e, jakarta.servlet.http.HttpServletRequest request) {
        String message=request.getRequestURI().endsWith("/map/import")
            ? "PGM tối đa 25 MiB, YAML tối đa 64 KiB; tổng request tối đa 27 MiB."
            : request.getRequestURI().matches("/api/gateway/robots/[^/]+/media/[^/]+/upload")
            ? "Media tối đa 26.214.400 byte." : "Ảnh tối đa 5.242.880 byte.";
        return ResponseEntity.status(413).body(new ApiError("FILE_TOO_LARGE", message));
    }
    @ExceptionHandler({org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class,
        org.springframework.web.bind.MissingServletRequestParameterException.class,
        org.springframework.web.multipart.support.MissingServletRequestPartException.class,
        org.springframework.web.method.annotation.HandlerMethodValidationException.class,
        jakarta.validation.ConstraintViolationException.class})
    ResponseEntity<ApiError> invalidParameter(Exception e) {
        return ResponseEntity.badRequest().body(new ApiError("INVALID_REQUEST", "Tham số yêu cầu không hợp lệ."));
    }
    @ExceptionHandler(org.springframework.web.HttpMediaTypeNotSupportedException.class)
    ResponseEntity<ApiError> mediaType(Exception e) {
        return ResponseEntity.status(415).body(new ApiError("UNSUPPORTED_MEDIA_TYPE", "Content-Type không được hỗ trợ."));
    }
}
