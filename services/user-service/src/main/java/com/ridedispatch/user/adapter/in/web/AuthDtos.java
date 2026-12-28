package com.ridedispatch.user.adapter.in.web;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.ridedispatch.common.domain.Role;
import com.ridedispatch.common.domain.VehicleType;
import com.ridedispatch.user.application.TokenPair;
import com.ridedispatch.user.domain.Email;
import com.ridedispatch.user.domain.PhoneNumber;
import com.ridedispatch.user.domain.User;
import com.ridedispatch.user.domain.Vehicle;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** Request/response bodies of the auth API. Kept separate from the domain so the wire format can evolve independently. */
final class AuthDtos {

    private AuthDtos() {
    }

    record SignupRequest(
            @NotNull Role role,
            @NotBlank @Size(max = User.MAX_NAME_LENGTH) String name,
            @NotBlank @Size(max = Email.MAX_LENGTH) @jakarta.validation.constraints.Email String email,
            @NotBlank @Pattern(regexp = PhoneNumber.E164, message = "must be in E.164 format, e.g. +919812345678") String phone,
            @NotNull @Size(min = 10, max = 72) @MaxUtf8Bytes(72) String password,
            @Nullable @Valid VehicleDto vehicle) {

        @Override
        public String toString() {
            return "SignupRequest[role=" + role + ", email=" + email + "]";
        }
    }

    /** Required when {@code role} is DRIVER. */
    record VehicleDto(@NotNull VehicleType type, @NotBlank @Size(max = 20) String plate) {
    }

    record LoginRequest(@NotBlank String email, @NotBlank String password) {

        @Override
        public String toString() {
            return "LoginRequest[email=" + email + "]";
        }
    }

    record RefreshTokenRequest(@NotBlank @Size(max = 200) String refreshToken) {

        @Override
        public String toString() {
            return "RefreshTokenRequest[***]";
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record UserResponse(UUID id, Role role, String name, String email, String phone, Instant createdAt, @Nullable VehicleDto vehicle) {

        static UserResponse of(User user) {
            Vehicle v = user.vehicle();
            return new UserResponse(user.id(), user.role(), user.name(), user.email().value(), user.phone().value(),
                    user.createdAt(), v == null ? null : new VehicleDto(v.type(), v.plate()));
        }
    }

    /** RFC 6749 §5.1 field names, so standard OAuth client libraries understand the response. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record TokenResponse(
            @com.fasterxml.jackson.annotation.JsonProperty("access_token") String accessToken,
            @com.fasterxml.jackson.annotation.JsonProperty("token_type") String tokenType,
            @com.fasterxml.jackson.annotation.JsonProperty("expires_in") long expiresIn,
            @com.fasterxml.jackson.annotation.JsonProperty("refresh_token") String refreshToken,
            @com.fasterxml.jackson.annotation.JsonProperty("refresh_token_expires_in") long refreshTokenExpiresIn) {

        static TokenResponse of(TokenPair pair) {
            return new TokenResponse(pair.accessToken(), "Bearer", pair.accessTokenExpiresIn().toSeconds(),
                    pair.refreshToken(), pair.refreshTokenExpiresIn().toSeconds());
        }
    }
}
