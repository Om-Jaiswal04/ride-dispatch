package com.ridedispatch.user.application;

import com.ridedispatch.common.web.error.ErrorCode;
import org.springframework.http.HttpStatus;

/** user-service error codes (public API contract — never rename). */
public enum UserErrorCode implements ErrorCode {
    EMAIL_TAKEN(HttpStatus.CONFLICT, "Email already registered"),
    PHONE_TAKEN(HttpStatus.CONFLICT, "Phone number already registered"),
    PLATE_TAKEN(HttpStatus.CONFLICT, "Vehicle already registered"),
    INVALID_VEHICLE(HttpStatus.BAD_REQUEST, "Invalid vehicle"),
    INVALID_ROLE(HttpStatus.BAD_REQUEST, "Invalid role"),
    INVALID_CREDENTIALS(HttpStatus.UNAUTHORIZED, "Invalid credentials"),
    INVALID_REFRESH_TOKEN(HttpStatus.UNAUTHORIZED, "Invalid refresh token"),
    USER_NOT_FOUND(HttpStatus.NOT_FOUND, "User not found");

    private final HttpStatus status;
    private final String title;

    UserErrorCode(HttpStatus status, String title) {
        this.status = status;
        this.title = title;
    }

    @Override
    public String code() {
        return name();
    }

    @Override
    public HttpStatus status() {
        return status;
    }

    @Override
    public String title() {
        return title;
    }
}
