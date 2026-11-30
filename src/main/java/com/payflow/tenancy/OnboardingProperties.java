package com.payflow.tenancy;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "payflow.bootstrap")
public record OnboardingProperties(String platformOrgName, String adminEmail,
                                   String adminPassword) {
}
