package com.peraon.platform.core;

import com.peraon.platform.identity.AuthService;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/notifications")
public class NotificationController {
    private final AuthService auth;
    private final NotificationService notifications;

    public NotificationController(AuthService auth, NotificationService notifications) {
        this.auth = auth;
        this.notifications = notifications;
    }

    @GetMapping
    public Map<String, Object> list(HttpServletRequest req,
                                    @RequestParam(defaultValue = "30") int limit,
                                    @RequestParam(defaultValue = "false") boolean unreadOnly) {
        return notifications.listForUser(auth.current(req), limit, unreadOnly);
    }

    @PostMapping("/{id}/read")
    public Map<String, Object> markRead(HttpServletRequest req, @PathVariable long id) {
        notifications.markRead(auth.current(req), id);
        return Map.of("ok", true);
    }

    @PostMapping("/read-all")
    public Map<String, Object> markAllRead(HttpServletRequest req) {
        int updated = notifications.markAllRead(auth.current(req));
        return Map.of("ok", true, "updated", updated);
    }
}
