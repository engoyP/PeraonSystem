package com.peraon.platform.core;

import java.util.Set;

public record Actor(long id, String username, String displayName, Long departmentId,
                    Set<String> permissions, String scope) {
    public Actor {
        permissions = Set.copyOf(permissions);
    }

    public boolean has(String permission) {
        return permissions.contains(permission);
    }

    public void require(String permission) {
        if (!has(permission) || (permission.startsWith("admin.") && !has("admin.enter"))) {
            throw HttpError.forbidden();
        }
    }

    public boolean business() {
        return has("quality.read");
    }
}
