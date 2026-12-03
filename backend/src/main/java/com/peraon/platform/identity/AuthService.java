package com.peraon.platform.identity;

import com.peraon.platform.core.Actor;
import com.peraon.platform.core.Audit;
import com.peraon.platform.core.HttpError;
import com.peraon.platform.core.RedisCache;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;

@Service
public class AuthService {
    private static final String COOKIE = "peraon_session";
    private static final Duration MAX_AGE = Duration.ofHours(12);
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final BCryptPasswordEncoder PASSWORDS = new BCryptPasswordEncoder();
    private static final String DUMMY_HASH = PASSWORDS.encode("unused-password-for-unknown-users");

    private static final String ACTOR_QUERY = """
        SELECT u.id, u.username, u.display_name, u.department_id,
               ARRAY(SELECT DISTINCT p.permission FROM user_role ur
                     JOIN role_permission p ON p.role_id = ur.role_id
                     WHERE ur.user_id = u.id) AS permissions,
               (SELECT MAX(CASE r.data_scope WHEN 'ALL' THEN 3 WHEN 'DEPARTMENT' THEN 2
                                          WHEN 'OWN' THEN 1 ELSE 0 END)
                FROM user_role ur JOIN access_role r ON r.id = ur.role_id
                JOIN role_permission p ON p.role_id = r.id AND p.permission = 'quality.read'
                WHERE ur.user_id = u.id) AS scope_level
        FROM app_user u
        """;

    private static final String SESSION_CACHE_PREFIX = "peraon:session:";
    private static final Duration SESSION_CACHE_TTL = Duration.ofMinutes(15);

    private final JdbcTemplate db;
    private final Audit audit;
    private final RedisCache cache;
    private final boolean secure;

    public AuthService(JdbcTemplate db, Audit audit, RedisCache cache,
                       @Value("${platform.session.secure:false}") boolean secure) {
        this.db = db;
        this.audit = audit;
        this.cache = cache;
        this.secure = secure;
    }

    public Actor current(HttpServletRequest request) {
        String hash = sessionHash(request);
        if (hash == null) {
            throw HttpError.unauthorized();
        }
        String cacheKey = SESSION_CACHE_PREFIX + hash;
        return cache.get(cacheKey, Actor.class).orElseGet(() -> {
            Actor actor = findActor("""
                JOIN app_session s ON s.user_id = u.id
                WHERE u.active AND s.expires_at > now() AND s.token_hash = ?
                """, hash);
            cache.set(cacheKey, actor, SESSION_CACHE_TTL);
            return actor;
        });
    }

    @Transactional
    public Login login(HttpServletRequest request, String username, String password) {
        String loginName = username == null ? "" : username.strip().toLowerCase(Locale.ROOT);
        if (loginName.length() > 64 || password == null || password.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw invalidCredentials();
        }
        List<Credential> rows = db.query("""
            SELECT id, password_hash FROM app_user WHERE username = ? AND active FOR SHARE
            """, (rs, n) -> new Credential(rs.getLong("id"), rs.getString("password_hash")), loginName);
        Credential credential = rows.isEmpty() ? null : rows.getFirst();
        if (!PASSWORDS.matches(password, credential == null ? DUMMY_HASH : credential.hash()) || credential == null) {
            throw invalidCredentials();
        }
        Actor actor = findActor("WHERE u.active AND u.id = ?", credential.id());
        removeSession(request);
        byte[] random = new byte[32];
        RANDOM.nextBytes(random);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(random);
        db.update("""
            INSERT INTO app_session (token_hash, user_id, expires_at) VALUES (?, ?, now() + interval '12 hours')
            """, hashToken(token), actor.id());
        audit.log(actor, "session.login", "user", Long.toString(actor.id()));
        return new Login(actor, cookie(token, MAX_AGE));
    }

    public ResponseCookie logout(HttpServletRequest request) {
        removeSession(request);
        return cookie("", Duration.ZERO);
    }

    private void removeSession(HttpServletRequest request) {
        String oldHash = sessionHash(request);
        if (oldHash != null) {
            db.update("DELETE FROM app_session WHERE token_hash = ?", oldHash);
            cache.delete(SESSION_CACHE_PREFIX + oldHash);
        }
    }

    public List<UserOption> eligible(String permission) {
        return db.query("""
            SELECT DISTINCT u.id, u.username, u.display_name, u.department_id
            FROM app_user u JOIN user_role ur ON ur.user_id = u.id
            JOIN role_permission p ON p.role_id = ur.role_id
            WHERE u.active AND p.permission = ? ORDER BY u.display_name, u.id
            """, (rs, n) -> new UserOption(rs.getLong("id"), rs.getString("username"),
                rs.getString("display_name"), rs.getObject("department_id", Long.class)), permission);
    }

    public boolean eligible(long id, String permission) {
        return Boolean.TRUE.equals(db.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM app_user u JOIN user_role ur ON ur.user_id = u.id
                JOIN role_permission p ON p.role_id = ur.role_id
                WHERE u.active AND u.id = ? AND p.permission = ?)
            """, Boolean.class, id, permission));
    }

    public static String hashPassword(String password) {
        if (password == null || password.length() < 10 || password.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw HttpError.bad("密码至少需要 10 个字符，且不能超过 72 字节");
        }
        return PASSWORDS.encode(password);
    }

    private Actor findActor(String condition, Object value) {
        List<Actor> found = db.query(ACTOR_QUERY + condition, (rs, n) -> {
            String scope = switch (rs.getInt("scope_level")) {
                case 3 -> "ALL";
                case 2 -> "DEPARTMENT";
                case 1 -> "OWN";
                default -> "NONE";
            };
            return new Actor(rs.getLong("id"), rs.getString("username"), rs.getString("display_name"),
                rs.getObject("department_id", Long.class),
                Set.copyOf(Arrays.asList((String[]) rs.getArray("permissions").getArray())), scope);
        }, value);
        return found.stream().findFirst().orElseThrow(HttpError::unauthorized);
    }

    private ResponseCookie cookie(String value, Duration age) {
        return ResponseCookie.from(COOKIE, value).httpOnly(true).secure(secure)
            .sameSite("Strict").path("/").maxAge(age).build();
    }

    private static String sessionHash(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) {
            return null;
        }
        return Arrays.stream(cookies).filter(cookie -> COOKIE.equals(cookie.getName()))
            .map(Cookie::getValue).filter(value -> value.matches("[A-Za-z0-9_-]{43}"))
            .map(AuthService::hashToken).findFirst().orElse(null);
    }

    private static String hashToken(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(token.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static HttpError invalidCredentials() {
        return new HttpError(HttpStatus.UNAUTHORIZED, "用户名或密码不正确");
    }

    private record Credential(long id, String hash) {}
    public record UserOption(long id, String username, String displayName, Long departmentId) {}
    public record Login(Actor actor, ResponseCookie cookie) {}
}
