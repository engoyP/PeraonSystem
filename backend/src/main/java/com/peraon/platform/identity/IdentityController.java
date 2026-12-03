package com.peraon.platform.identity;

import com.peraon.platform.core.Actor;
import com.peraon.platform.core.HttpError;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
class IdentityController {
    private final AuthService auth;
    private final IdentityAdmin admin;

    IdentityController(AuthService auth, IdentityAdmin admin) {
        this.auth = auth;
        this.admin = admin;
    }

    @GetMapping("/api/dictionary")
    List<IdentityAdmin.DictionaryEntry> dictionary(HttpServletRequest request, @RequestParam(required = false) String kind) {
        auth.current(request).require("quality.read");
        return admin.dictionary(kind, false);
    }

    @GetMapping("/api/users")
    List<AuthService.UserOption> eligible(HttpServletRequest request,
                                          @RequestParam(defaultValue = "quality.process") String permission) {
        Actor actor = auth.current(request);
        actor.require("quality.read");
        return switch (permission) {
            case "quality.process" -> auth.eligible(permission);
            case "quality.read" -> {
                actor.require("quality.process");
                yield auth.eligible(permission);
            }
            default -> throw HttpError.bad("成员筛选类型无效");
        };
    }

    @GetMapping("/api/admin/users")
    List<IdentityAdmin.UserView> users(HttpServletRequest request) {
        authorized(request, "admin.identity");
        return admin.users();
    }

    @PostMapping("/api/admin/users")
    IdentityAdmin.UserView addUser(HttpServletRequest request, @RequestBody IdentityAdmin.UserInput input) {
        return admin.saveUser(authorized(request, "admin.identity"), null, input);
    }

    @PutMapping("/api/admin/users/{id}")
    IdentityAdmin.UserView updateUser(HttpServletRequest request, @PathVariable long id,
                                      @RequestBody IdentityAdmin.UserInput input) {
        return admin.saveUser(authorized(request, "admin.identity"), id, input);
    }

    @GetMapping("/api/admin/roles")
    List<IdentityAdmin.RoleView> roles(HttpServletRequest request) {
        authorized(request, "admin.identity");
        return admin.roles();
    }

    @GetMapping("/api/admin/permissions")
    List<String> permissions(HttpServletRequest request) {
        authorized(request, "admin.identity");
        return IdentityAdmin.PERMISSIONS;
    }

    @PostMapping("/api/admin/roles")
    IdentityAdmin.RoleView addRole(HttpServletRequest request, @RequestBody IdentityAdmin.RoleInput input) {
        return admin.saveRole(authorized(request, "admin.identity"), null, input);
    }

    @PutMapping("/api/admin/roles/{id}")
    IdentityAdmin.RoleView updateRole(HttpServletRequest request, @PathVariable long id,
                                      @RequestBody IdentityAdmin.RoleInput input) {
        return admin.saveRole(authorized(request, "admin.identity"), id, input);
    }

    @GetMapping("/api/admin/departments")
    List<IdentityAdmin.Department> departments(HttpServletRequest request) {
        authorized(request, "admin.identity");
        return admin.departments();
    }

    @PostMapping("/api/admin/departments")
    IdentityAdmin.Department addDepartment(HttpServletRequest request, @RequestBody IdentityAdmin.DepartmentInput input) {
        return admin.saveDepartment(authorized(request, "admin.identity"), null, input);
    }

    @PutMapping("/api/admin/departments/{id}")
    IdentityAdmin.Department updateDepartment(HttpServletRequest request, @PathVariable long id,
                                               @RequestBody IdentityAdmin.DepartmentInput input) {
        return admin.saveDepartment(authorized(request, "admin.identity"), id, input);
    }

    @GetMapping("/api/admin/dictionary")
    List<IdentityAdmin.DictionaryEntry> dictionaryAdmin(HttpServletRequest request,
                                                       @RequestParam(required = false) String kind) {
        authorized(request, "admin.dictionary");
        return admin.dictionary(kind, true);
    }

    @PostMapping("/api/admin/dictionary")
    IdentityAdmin.DictionaryEntry addDictionary(HttpServletRequest request,
                                                @RequestBody IdentityAdmin.DictionaryInput input) {
        return admin.saveDictionary(authorized(request, "admin.dictionary"), null, input);
    }

    @PutMapping("/api/admin/dictionary/{id}")
    IdentityAdmin.DictionaryEntry updateDictionary(HttpServletRequest request, @PathVariable long id,
                                                   @RequestBody IdentityAdmin.DictionaryInput input) {
        return admin.saveDictionary(authorized(request, "admin.dictionary"), id, input);
    }

    @GetMapping("/api/admin/audit")
    List<IdentityAdmin.AuditEntry> audit(HttpServletRequest request, @RequestParam(required = false) Long before,
                                         @RequestParam(defaultValue = "100") int limit) {
        authorized(request, "admin.audit");
        return admin.audit(before, limit);
    }

    private Actor authorized(HttpServletRequest request, String permission) {
        Actor actor = auth.current(request);
        actor.require(permission);
        return actor;
    }
}
