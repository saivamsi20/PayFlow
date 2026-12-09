package com.payflow.tenancy.controller;

import com.payflow.common.error.ApiProblemException;
import com.payflow.common.error.ErrorCode;
import com.payflow.common.web.PageCursor;
import com.payflow.tenancy.CurrentUser;
import com.payflow.tenancy.Role;
import com.payflow.tenancy.UserAccount;
import com.payflow.tenancy.UserRepository;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * User management (FR-1.3): a MERCHANT_ADMIN creates users in their own
 * organization with role MERCHANT_ADMIN, FINANCE_MANAGER or DEVELOPER. No
 * API creates a PLATFORM_ADMIN. Emails are unique across the system.
 */
@RestController
@RequestMapping("/v1/users")
@PreAuthorize("hasRole('MERCHANT_ADMIN')")
public class UsersController {

    private final UserRepository users;
    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder(12);

    public UsersController(UserRepository users) {
        this.users = users;
    }

    public record CreateUserRequest(
            @NotBlank @Email String email,
            @NotBlank @Size(min = 12, max = 128,
                    message = "Password must be at least 12 characters") String password,
            @NotBlank String role) {
    }

    @PostMapping
    public ResponseEntity<Map<String, Object>> create(@Valid @RequestBody CreateUserRequest req) {
        Role role = parseRole(req.role());
        if (users.findByEmailIgnoreCase(req.email()).isPresent()) {
            throw new ApiProblemException(ErrorCode.EMAIL_ALREADY_REGISTERED,
                    "Email is already registered");
        }
        UserAccount user = users.save(new UserAccount(CurrentUser.organizationId(),
                req.email(), encoder.encode(req.password()), role));
        return ResponseEntity.status(HttpStatus.CREATED).body(userView(user));
    }

    /** Newest first, keyset-paginated (openapi UserPage). */
    @GetMapping
    public Map<String, Object> list(@RequestParam(defaultValue = "50") int limit,
                                    @RequestParam(required = false) String cursor) {
        Pageable page = PageRequest.of(0, Math.min(Math.max(limit, 1), 200));
        PageCursor.Cursor c = cursor == null ? null : PageCursor.decode(cursor);
        UUID org = CurrentUser.organizationId();
        List<UserAccount> rows = users.pageByOrg(org,
                c == null ? null : c.createdAt(), c == null ? null : c.id(), page);
        List<Map<String, Object>> items = rows.stream().map(UsersController::userView).toList();
        String next = null;
        if (rows.size() == Math.min(Math.max(limit, 1), 200)) {
            UserAccount last = rows.get(rows.size() - 1);
            next = PageCursor.encode(last.getCreatedAt(), last.getId());
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("items", items);
        body.put("next_cursor", next);
        return body;
    }

    private static Role parseRole(String value) {
        try {
            Role role = Role.valueOf(value);
            if (role == Role.PLATFORM_ADMIN) {
                throw new IllegalArgumentException("PLATFORM_ADMIN");
            }
            return role;
        } catch (IllegalArgumentException e) {
            throw new ApiProblemException(ErrorCode.VALIDATION_FAILED,
                    "role must be MERCHANT_ADMIN, FINANCE_MANAGER or DEVELOPER");
        }
    }

    static Map<String, Object> userView(UserAccount user) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("id", user.getId().toString());
        body.put("organization_id", user.getOrganizationId().toString());
        body.put("email", user.getEmail());
        body.put("role", user.getRole().name());
        body.put("created_at", user.getCreatedAt().toString());
        return body;
    }
}
