package com.ridedispatch.user.application;

import java.time.Duration;

/** What a successful login or refresh returns to the client. */
public record TokenPair(String accessToken, Duration accessTokenExpiresIn, String refreshToken, Duration refreshTokenExpiresIn) {

    /** Never log tokens. */
    @Override
    public String toString() {
        return "TokenPair[accessTokenExpiresIn=" + accessTokenExpiresIn + ", refreshTokenExpiresIn=" + refreshTokenExpiresIn + "]";
    }
}
