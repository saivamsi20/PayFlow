package com.payflow.security;

import com.payflow.common.error.ApiProblemException;
import com.payflow.common.error.ProblemResponseWriter;
import com.payflow.common.correlation.CorrelationIdFilter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.util.matcher.AntPathRequestMatcher;

/**
 * Stateless security chain (PRD 7.4): correlation -> rate limit -> API key
 * or JWT authentication; RBAC enforced with method security; RFC 7807 on
 * every denial, including the ones raised inside the chain itself.
 */
@Configuration
@EnableMethodSecurity
public class SecurityConfig {

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http,
                                          CorrelationIdFilter correlationIdFilter,
                                          RateLimitFilter rateLimitFilter,
                                          ApiKeyAuthFilter apiKeyAuthFilter,
                                          JwtAuthFilter jwtAuthFilter,
                                          ProblemResponseWriter problems) throws Exception {
        http.csrf(csrf -> csrf.disable())
                .cors(cors -> cors.disable())
                .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(
                                new AntPathRequestMatcher("/v1/organizations", "POST"),
                                new AntPathRequestMatcher("/v1/organizations/*/sub-vendors", "POST"),
                                new AntPathRequestMatcher("/v1/auth/login", "POST"),
                                new AntPathRequestMatcher("/v1/auth/refresh", "POST"),
                                new AntPathRequestMatcher("/v1/auth/logout", "POST"),
                                // FR-1.6 password reset: pre-auth by design, IP-bucketed
                                new AntPathRequestMatcher("/v1/auth/forgot-password", "POST"),
                                new AntPathRequestMatcher("/v1/auth/verify-reset-otp", "POST"),
                                new AntPathRequestMatcher("/v1/auth/reset-password", "POST"),
                                new AntPathRequestMatcher("/actuator/health/**"),
                                new AntPathRequestMatcher("/actuator/prometheus"))
                        .permitAll()
                        .anyRequest().authenticated())
                .exceptionHandling(eh -> eh
                        // 401 UNAUTHENTICATED problem+json when no credential authenticated
                        .authenticationEntryPoint((req, res, ex) -> problems.write(req, res,
                                new ApiProblemException(com.payflow.common.error.ErrorCode.UNAUTHENTICATED,
                                        "Authentication required")))
                        // 403 FORBIDDEN problem+json for authorization denials
                        .accessDeniedHandler((req, res, ex) -> problems.write(req, res,
                                ApiProblemException.forbidden("Role or key scope denies the action"))))
                .addFilterBefore(correlationIdFilter, UsernamePasswordAuthenticationFilter.class)
                .addFilterBefore(rateLimitFilter, UsernamePasswordAuthenticationFilter.class)
                .addFilterBefore(apiKeyAuthFilter, UsernamePasswordAuthenticationFilter.class)
                .addFilterBefore(jwtAuthFilter, UsernamePasswordAuthenticationFilter.class);
        return http.build();
    }
}
