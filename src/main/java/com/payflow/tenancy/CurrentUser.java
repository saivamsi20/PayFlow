package com.payflow.tenancy;

import com.payflow.common.error.ApiProblemException;
import com.payflow.common.error.ErrorCode;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.UUID;

/**
 * Access helpers for controllers: the caller's organization for API-key
 * calls and the caller's user identity for JWT calls (FR-1.7).
 */
public final class CurrentUser {

    private CurrentUser() {
    }

    /** Organization of the caller, whatever credential type was used. */
    public static UUID organizationId() {
        Authentication a = SecurityContextHolder.getContext().getAuthentication();
        if (a instanceof com.payflow.security.UserAuthentication ua) {
            return ua.getOrganizationId();
        }
        if (a instanceof com.payflow.security.ApiKeyAuthentication ka) {
            return ka.getOrganizationId();
        }
        throw new ApiProblemException(ErrorCode.UNAUTHENTICATED, "No authenticated caller");
    }

    /** Requires a user JWT; API-key calls cannot perform user-only actions. */
    public static com.payflow.security.UserAuthentication requireUser() {
        Authentication a = SecurityContextHolder.getContext().getAuthentication();
        if (a instanceof com.payflow.security.UserAuthentication ua) {
            return ua;
        }
        throw new ApiProblemException(ErrorCode.FORBIDDEN,
                "This action requires a user JWT, not an API key");
    }

    public static Role role() {
        return requireUser().role();
    }
}
