package com.example.interview;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.time.Duration;
import java.util.Locale;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/auth")
class AuthController {
    private static final String COOKIE = "interview_refresh";
    private final AuthAttemptLimit logins = new AuthAttemptLimit(5, 60);
    private final AuthAttemptLimit registrations = new AuthAttemptLimit(3, 30);
    private final JdbcClient db;
    private final BCryptPasswordEncoder passwords;
    private final String dummyHash;
    private final AuthSessions sessions;
    private final InterviewRepository interviews;

    AuthController(JdbcClient db, BCryptPasswordEncoder passwords,
            AuthSessions sessions, InterviewRepository interviews) {
        this.db = db;
        this.passwords = passwords;
        this.dummyHash = passwords.encode(UUID.randomUUID().toString());
        this.sessions = sessions;
        this.interviews = interviews;
    }

    record Credentials(@NotBlank @Email @Size(max = 254) String email, @NotBlank String password, String name) {
        Credentials {
            if (email != null) email = email.strip().toLowerCase(Locale.ROOT);
        }

        void checkPasswordLength() {
            if (password.codePointCount(0, password.length()) < 8
                    || password.getBytes(StandardCharsets.UTF_8).length > 72) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "Use at least 8 characters and at most 72 UTF-8 bytes for your password.");
            }
        }
    }

    private static String checkedName(String value) {
        String name = value == null ? "" : value.strip();
        if (value == null || value.codePoints().anyMatch(Character::isISOControl)
                || name.isBlank() || name.length() > 80 || name.codePoints().allMatch(Character::isSpaceChar)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Enter a display name of 1 to 80 characters without control characters.");
        }
        return name;
    }

    private record Account(UUID id, String passwordHash, String name) {}
    record ProfileUpdate(String name) {}
    record Profile(UUID id, String email, String name) {}
    record LegacyHistory(long count) {}

    @PostMapping("/register")
    @Transactional
    ResponseEntity<AuthSessions.Access> register(@Valid @RequestBody Credentials credentials,
            @CookieValue(name = COOKIE, defaultValue = "") String previous, HttpServletRequest request) {
        credentials.checkPasswordLength();
        // Older clients register with only an email address and password.
        String name = credentials.name() == null ? null : checkedName(credentials.name());
        registrations.check(credentials.email());
        UUID id = UUID.randomUUID();
        try {
            db.sql("INSERT INTO app_users (id, email, password_hash, display_name) VALUES (?, ?, ?, ?)")
                    .params(id, credentials.email(), passwords.encode(credentials.password()), name).update();
        } catch (DuplicateKeyException duplicate) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This email is already registered. Sign in instead.");
        }
        return signedIn(sessions.start(id, credentials.email(), name, previous), request, HttpStatus.CREATED);
    }

    @PostMapping("/login")
    @Transactional
    ResponseEntity<AuthSessions.Access> login(@Valid @RequestBody Credentials credentials,
            @CookieValue(name = COOKIE, defaultValue = "") String previous, HttpServletRequest request) {
        credentials.checkPasswordLength();
        logins.check(credentials.email());
        Account account = db.sql("SELECT id, password_hash, display_name FROM app_users WHERE email = ?")
                .param(credentials.email())
                .query((rs, index) -> new Account(rs.getObject("id", UUID.class),
                        rs.getString("password_hash"), rs.getString("display_name")))
                .optional().orElse(null);
        boolean matches = passwords.matches(credentials.password(), account == null ? dummyHash : account.passwordHash());
        if (!matches || account == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,
                    "New here? Create an account first. Already registered? Check your email and password.");
        }
        return signedIn(sessions.start(account.id(), credentials.email(), account.name(), previous),
                request, HttpStatus.OK);
    }

    @PutMapping("/profile")
    @Transactional
    ResponseEntity<Profile> updateProfile(Principal user, @RequestBody ProfileUpdate update) {
        UUID id = UUID.fromString(user.getName());
        String name = checkedName(update.name());
        int changed = db.sql("UPDATE app_users SET display_name = ? WHERE id = ?").params(name, id).update();
        if (changed != 1) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Please sign in again.");
        }
        String email = db.sql("SELECT email FROM app_users WHERE id = ?").param(id).query(String.class).single();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new Profile(id, email, name));
    }

    @PostMapping("/refresh")
    ResponseEntity<AuthSessions.Access> refresh(@CookieValue(name = COOKIE, defaultValue = "") String token,
            HttpServletRequest request) {
        return signedIn(sessions.refresh(token), request, HttpStatus.OK);
    }

    @PostMapping("/logout")
    ResponseEntity<Void> logout(@CookieValue(name = COOKIE, defaultValue = "") String token,
            HttpServletRequest request) {
        sessions.revoke(token);
        return ResponseEntity.noContent().header(HttpHeaders.SET_COOKIE, cookie("", request, Duration.ZERO)).build();
    }

    @GetMapping("/legacy")
    LegacyHistory preview(@RequestHeader("X-Workspace-Key") UUID workspace) {
        return new LegacyHistory(interviews.countByWorkspaceAndAccountIdIsNull(workspace));
    }

    @PostMapping("/legacy")
    @Transactional
    LegacyHistory claim(Principal user, @RequestHeader("X-Workspace-Key") UUID workspace) {
        return new LegacyHistory(interviews.claim(workspace, UUID.fromString(user.getName())));
    }

    private ResponseEntity<AuthSessions.Access> signedIn(AuthSessions.Login login, HttpServletRequest request,
            HttpStatus status) {
        return ResponseEntity.status(status)
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.SET_COOKIE, cookie(login.refreshToken(), request, login.remaining()))
                .body(login.access());
    }

    private String cookie(String value, HttpServletRequest request, Duration lifetime) {
        return ResponseCookie.from(COOKIE, value).httpOnly(true).secure(request.isSecure())
                .sameSite("Strict").path("/api/auth").maxAge(lifetime).build().toString();
    }
}
