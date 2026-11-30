package com.payflow.common.chaos;

import com.payflow.common.error.ApiProblemException;
import com.payflow.common.error.ErrorCode;
import org.springframework.stereotype.Component;

/** Guard for every chaos entry point (FR-7.8). */
@Component
public class ChaosGuard {

    private final ChaosProperties properties;

    public ChaosGuard(ChaosProperties properties) {
        this.properties = properties;
    }

    public void requireEnabled() {
        if (!properties.enabled()) {
            throw new ApiProblemException(ErrorCode.CHAOS_DISABLED,
                    "Chaos is disabled in this environment");
        }
    }

    public boolean isEnabled() {
        return properties.enabled();
    }
}
