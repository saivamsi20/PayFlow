package com.payflow.common.chaos;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** FR-7.8: chaos headers and chaos_mode are honored only when this is true. */
@ConfigurationProperties(prefix = "payflow.chaos")
public record ChaosProperties(boolean enabled) {
}
