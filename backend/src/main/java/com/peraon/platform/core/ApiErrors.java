package com.peraon.platform.core;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.ServletRequestBindingException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

@RestControllerAdvice
class ApiErrors {
    @ExceptionHandler(HttpError.class)
    ResponseEntity<Message> domain(HttpError failure) {
        return ResponseEntity.status(failure.status()).body(new Message(failure.getMessage()));
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentNotValidException.class,
        ServletRequestBindingException.class, MethodArgumentTypeMismatchException.class})
    ResponseEntity<Message> invalid() {
        return ResponseEntity.badRequest().body(new Message("请求格式有误或缺少必填字段"));
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    ResponseEntity<Message> uploadSize() {
        return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE).body(new Message("文件超过上传大小限制"));
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    ResponseEntity<Message> conflict() {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new Message("编号重复或引用的数据已变更"));
    }

    record Message(String message) {}
}
