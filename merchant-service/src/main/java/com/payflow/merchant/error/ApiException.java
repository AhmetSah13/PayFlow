package com.payflow.merchant.error;

import org.springframework.http.HttpStatus;

/**
 * Business error rendered as an RFC 9457 Problem Details response.
 * The {@code code} becomes the problem type ({@code urn:payflow:problem:<code>}) so clients can branch on it.
 */
public class ApiException extends RuntimeException {

    private final HttpStatus status;
    private final String code;
    private final String title;

    public ApiException(HttpStatus status, String code, String title, String detail) {
        super(detail);
        this.status = status;
        this.code = code;
        this.title = title;
    }

    public HttpStatus status() {
        return status;
    }

    public String code() {
        return code;
    }

    public String title() {
        return title;
    }
}
