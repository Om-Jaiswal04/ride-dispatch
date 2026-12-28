package com.ridedispatch.user.adapter.in.web;

import com.ridedispatch.common.web.error.ApiException;
import com.ridedispatch.user.adapter.in.web.AuthDtos.LoginRequest;
import com.ridedispatch.user.adapter.in.web.AuthDtos.RefreshTokenRequest;
import com.ridedispatch.user.adapter.in.web.AuthDtos.SignupRequest;
import com.ridedispatch.user.adapter.in.web.AuthDtos.TokenResponse;
import com.ridedispatch.user.adapter.in.web.AuthDtos.UserResponse;
import com.ridedispatch.user.application.AuthService;
import com.ridedispatch.user.application.RefreshOutcome;
import com.ridedispatch.user.application.UserErrorCode;
import com.ridedispatch.user.domain.User;
import com.ridedispatch.user.domain.Vehicle;
import jakarta.validation.Valid;
import java.net.URI;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth")
class AuthController {

    private final AuthService auth;

    AuthController(AuthService auth) {
        this.auth = auth;
    }

    @PostMapping("/signup")
    ResponseEntity<UserResponse> signup(@Valid @RequestBody SignupRequest request) {
        Vehicle vehicle = request.vehicle() == null ? null : toVehicle(request.vehicle());
        User user = auth.signup(new AuthService.SignupCommand(
                request.role(), request.name(), request.email(), request.phone(), request.password(), vehicle));
        return ResponseEntity.created(URI.create("/api/v1/users/me")).body(UserResponse.of(user));
    }

    @PostMapping("/login")
    ResponseEntity<TokenResponse> login(@Valid @RequestBody LoginRequest request) {
        return tokens(TokenResponse.of(auth.login(request.email(), request.password())));
    }

    @PostMapping("/refresh")
    ResponseEntity<TokenResponse> refresh(@Valid @RequestBody RefreshTokenRequest request) {
        return switch (auth.refresh(request.refreshToken())) {
            case RefreshOutcome.Rotated rotated -> tokens(TokenResponse.of(rotated.tokens()));
            // Same answer for unknown/expired/replayed: the client must log in again either way.
            case RefreshOutcome.Rejected rejected -> throw new ApiException(
                    UserErrorCode.INVALID_REFRESH_TOKEN, "The refresh token is invalid or expired. Log in again.");
        };
    }

    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void logout(@Valid @RequestBody RefreshTokenRequest request) {
        auth.logout(request.refreshToken());
    }

    private static Vehicle toVehicle(AuthDtos.VehicleDto dto) {
        try {
            return new Vehicle(dto.type(), dto.plate());
        } catch (IllegalArgumentException e) {
            throw new ApiException(UserErrorCode.INVALID_VEHICLE, "Vehicle plate must be 4-12 letters or digits.");
        }
    }

    /** Token responses must never be cached by browsers or proxies (RFC 6749 §5.1). */
    private static ResponseEntity<TokenResponse> tokens(TokenResponse body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).header("Pragma", "no-cache").body(body);
    }
}
