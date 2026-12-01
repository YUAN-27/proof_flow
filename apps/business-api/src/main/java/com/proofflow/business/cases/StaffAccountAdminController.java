package com.proofflow.business.cases;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Staff account operations for operators, guarded by {@link StaffAdminTokenFilter}.
 *
 * Passwords are hashed here; no response ever carries password material.
 */
@RestController
@RequestMapping(StaffAccountAdminController.PATH)
@ConditionalOnProperty(name = "proofflow.staff.enabled", havingValue = "true")
class StaffAccountAdminController {
    static final String PATH = "/api/v1/admin/staff";
    private static final int MIN_PASSWORD_BYTES = 12;
    private static final int MAX_PASSWORD_BYTES = 72;
    private static final int MAX_ID_CHARACTERS = 191;
    private static final String USERNAME_PATTERN = "[a-z0-9][a-z0-9._-]{0,63}";

    private final StaffAccountRepository accounts;
    private final BCryptPasswordEncoder passwordEncoder = new BCryptPasswordEncoder();

    StaffAccountAdminController(StaffAccountRepository accounts) {
        this.accounts = accounts;
    }

    @PostMapping
    ResponseEntity<StaffAccountView> create(@RequestBody JsonNode body) {
        String username = requiredUsername(body.path("username"));
        String password = requiredPassword(body.path("password"));
        String tenantId = requiredId(body.path("tenantId"), "tenantId");
        String actorId = requiredId(body.path("actorId"), "actorId");
        accounts.create(new StaffAccountRepository.StaffAccountRecord(username, passwordEncoder.encode(password),
            true, 0, tenantId, actorId));
        return ResponseEntity.created(URI.create(PATH + "/" + username))
            .body(findRequired(username));
    }

    @GetMapping
    List<StaffAccountView> list() {
        return accounts.list().stream().map(StaffAccountView::from).toList();
    }

    @PatchMapping("/{username}")
    StaffAccountView updateEnabled(@PathVariable String username, @RequestBody JsonNode body) {
        requireUsername(username);
        JsonNode enabled = body.path("enabled");
        if (!enabled.isBoolean()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "enabled must be a boolean");
        }
        accounts.setEnabled(username, enabled.booleanValue());
        return findRequired(username);
    }

    @PostMapping("/{username}/password")
    ResponseEntity<Void> resetPassword(@PathVariable String username, @RequestBody JsonNode body) {
        requireUsername(username);
        accounts.resetPassword(username, passwordEncoder.encode(requiredPassword(body.path("password"))));
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{username}/sessions/revoke")
    ResponseEntity<Void> revokeSessions(@PathVariable String username) {
        requireUsername(username);
        accounts.revokeSessions(username);
        return ResponseEntity.noContent().build();
    }

    @ExceptionHandler(UnknownStaffAccount.class)
    ProblemDetail unknownAccount(UnknownStaffAccount unknown) {
        return ProblemDetail.forStatus(HttpStatus.NOT_FOUND);
    }

    @ExceptionHandler(DuplicateStaffAccount.class)
    ProblemDetail duplicateAccount(DuplicateStaffAccount duplicate) {
        ProblemDetail problem = ProblemDetail.forStatus(HttpStatus.CONFLICT);
        problem.setProperty("code", "STAFF_ACCOUNT_EXISTS");
        return problem;
    }

    @ExceptionHandler(StaffAccountStoreException.class)
    ProblemDetail storeUnavailable(StaffAccountStoreException unavailable) {
        ProblemDetail problem = ProblemDetail.forStatus(HttpStatus.SERVICE_UNAVAILABLE);
        problem.setProperty("code", "STAFF_STORE_UNAVAILABLE");
        return problem;
    }

    private StaffAccountView findRequired(String username) {
        return accounts.find(username).map(StaffAccountView::from)
            .orElseThrow(() -> new UnknownStaffAccount(username));
    }

    private static String requiredUsername(JsonNode username) {
        if (!username.isTextual()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "username must be a string");
        }
        String value = username.textValue();
        requireUsername(value);
        return value;
    }

    private static void requireUsername(String username) {
        if (username == null || !username.matches(USERNAME_PATTERN)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                "username must match " + USERNAME_PATTERN);
        }
    }

    private static String requiredPassword(JsonNode password) {
        if (!password.isTextual()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "password must be a string");
        }
        String value = password.textValue();
        int bytes = value.getBytes(StandardCharsets.UTF_8).length;
        if (bytes < MIN_PASSWORD_BYTES || bytes > MAX_PASSWORD_BYTES) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                "password must contain " + MIN_PASSWORD_BYTES + " to " + MAX_PASSWORD_BYTES + " UTF-8 bytes");
        }
        return value;
    }

    private static String requiredId(JsonNode id, String field) {
        if (!id.isTextual()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, field + " must be a string");
        }
        String value = id.textValue().strip();
        if (value.isEmpty() || value.length() > MAX_ID_CHARACTERS) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                field + " must be a nonblank value of at most " + MAX_ID_CHARACTERS + " characters");
        }
        return value;
    }

    record StaffAccountView(String username, String tenantId, String actorId, boolean enabled, int sessionEpoch) {
        static StaffAccountView from(StaffAccountRepository.StaffAccountRecord account) {
            return new StaffAccountView(account.username(), account.tenantId(), account.actorId(), account.enabled(),
                account.sessionEpoch());
        }
    }
}
