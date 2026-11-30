package com.payflow.security;

import com.payflow.common.error.ApiProblemException;
import com.payflow.common.error.ErrorCode;
import com.payflow.common.correlation.CorrelationIdFilter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.util.matcher.AntPathRequestMatcher;

/**
 * Stateless security chain (PRD 7.4): correlation -> rate limit -> API key
 * or JWT authentication; RBAC enforced with method security; RFC 7807 on
 * every denial.
 */
@Configuration
@EnableMethodSecurity
public class SecurityConfig {

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http,
                                          CorrelationIdFilter correlationIdFilter,
                                          RateLimitFilter rateLimitFilter,
                                          ApiKeyAuthFilter apiKeyAuthFilter,
                                          JwtAuthFilter jwtAuthFilter) throws Exception {
        var problemHandler = new RawProblemAuthenticationEntryPoint();

        http.csrf(csrf -> csrf.disable())
                .cors(cors -> cors.disable())
                .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(
                                new AntPathRequestMatcher("/v1/organizations", "POST"),
                                new AntPathRequestMatcher("/v1/auth/login", "POST"),
                                new AntPathRequestMatcher("/v1/auth/refresh", "POST"),
                                new AntPathRequestMatcher("/actuator/health/**"),
                                new AntPathRequestMatcher("/actuator/prometheus"))
                        .permitAll()
                        .anyRequest().authenticated())
                .exceptionHandling(eh -> eh
                        .authenticationEntryPoint(problemHandler)
                        .accessDeniedHandler((req, res, ex) ->
                                RawProblemAuthenticationEntryPoint.write(res, HttpStatus.FORBIDDEN,
                                        ErrorCode.FORBIDDEN)))
                .addFilterBefore(correlationIdFilter, UsernamePasswordAuthenticationFilter.class)
                .addFilterBefore(rateLimitFilter, UsernamePasswordAuthenticationFilter.class)
                .addFilterBefore(apiKeyAuthFilter, UsernamePasswordAuthenticationFilter.class)
                .addFilterBefore(jwtAuthFilter, UsernamePasswordAuthenticationFilter.class);
        return http.build();
    }

    /** Writes 401 UNAUTHENTICATED as problem+json before authentication exists. */
    static final class RawProblemAuthenticationEntryPoint
            implements org.springframework.security.web.AuthenticationEntryPoint {

        @Override
        public void commence(HttpServletRequest req, HttpServletResponse res,
                             org.springframework.security.core.AuthenticationException ex)
                throws java.io.IOException {
            write(res, HttpStatus.UNAUTHORIZED, ErrorCode.UNAUTHENTICATED);
        }

        static void write(HttpServletResponse res, HttpStatus status, ErrorCode code)
                throws java.io.IOException {
            res.setStatus(status.value());
            res.setContentType("application/problem+json");
            res.getWriter().write("{\"title\":\"" + code.title() + "\",\"status\":"
                    + status.value() + ",\"code\":\"" + code.name() + "\"}");
        }
    }

    /** Kept for controllers that must raise 401 explicitly. */
    public static ApiProblemException unauthenticated(String detail) {
        return new ApiProblemException(ErrorCode.UNAUTHENTICATED, detail);
    }
}
