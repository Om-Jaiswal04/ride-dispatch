package com.ridedispatch.user.adapter.in.web;

import com.ridedispatch.common.security.AuthenticatedUser;
import com.ridedispatch.user.adapter.in.web.AuthDtos.UserResponse;
import com.ridedispatch.user.application.AuthService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/users")
class UserController {

    private final AuthService auth;

    UserController(AuthService auth) {
        this.auth = auth;
    }

    @GetMapping("/me")
    UserResponse me(AuthenticatedUser user) {
        return UserResponse.of(auth.me(user.id()));
    }
}
