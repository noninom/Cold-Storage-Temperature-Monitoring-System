package com.coldstorage.server.auth;

public final class AuthException extends RuntimeException {

    private final int statusCode;
    private final String code;

    private AuthException(
        int statusCode,
        String code,
        String message
    ) {
        super(message);
        this.statusCode = statusCode;
        this.code = code;
    }

    private AuthException(
        int statusCode,
        String code,
        String message,
        Throwable cause
    ) {
        super(message, cause);
        this.statusCode = statusCode;
        this.code = code;
    }

    public int getStatusCode() {
        return statusCode;
    }

    public String getCode() {
        return code;
    }

    public static AuthException validationError() {

        return new AuthException(
            400,
            "VALIDATION_ERROR",
            "Username and password are required"
        );
    }

    public static AuthException unauthorized() {

        return new AuthException(
            401,
            "UNAUTHORIZED",
            "Invalid credentials or token"
        );
    }

    public static AuthException forbidden() {

        return new AuthException(
            403,
            "FORBIDDEN",
            "Administrator permission is required"
        );
    }

    public static AuthException internalError(
        Throwable cause
    ) {

        return new AuthException(
            500,
            "INTERNAL_ERROR",
            "Authentication service error",
            cause
        );
    }

    public ErrorResponse toResponse() {

        return new ErrorResponse(
            new ErrorDetail(code, getMessage())
        );
    }

    public record ErrorResponse(
        ErrorDetail error
    ) {
    }

    public record ErrorDetail(
        String code,
        String message
    ) {
    }
}
