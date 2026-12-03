package com.peraon.platform.identity;

import com.peraon.platform.core.Actor;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/session")
class SessionController {
    private final AuthService auth;

    SessionController(AuthService auth) {
        this.auth = auth;
    }

    @PostMapping
    ResponseEntity<Actor> login(HttpServletRequest request, @RequestBody Credentials input) {
        AuthService.Login result = auth.login(request, input.username(), input.password());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .header(HttpHeaders.SET_COOKIE, result.cookie().toString()).body(result.actor());
    }

    @GetMapping
    ResponseEntity<Actor> current(HttpServletRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(auth.current(request));
    }

    @DeleteMapping
    ResponseEntity<Void> logout(HttpServletRequest request) {
        return ResponseEntity.noContent().header(HttpHeaders.SET_COOKIE, auth.logout(request).toString()).build();
    }

    record Credentials(String username, String password) {}
}
