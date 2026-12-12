package com.payflow.security;

import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RateLimitFilterTest {

    @Test
    void preAuthenticationBucketUsesSocketPeerNotForwardedHeaderOrBearerToken()
            throws Exception {
        RedisBucketProvider buckets = mock(RedisBucketProvider.class);
        when(buckets.tryConsume(eq("rl:gen:ip:198.51.100.10"), eq("general")))
                .thenReturn(new RedisBucketProvider.Result(
                        RedisBucketProvider.Kind.ALLOWED, 199));
        RateLimitFilter filter = new RateLimitFilter(buckets);
        FilterChain chain = (request, response) -> { };

        for (String token : new String[] {"random-one", "random-two"}) {
            MockHttpServletRequest request =
                    new MockHttpServletRequest("GET", "/v1/analytics/overview");
            request.setRemoteAddr("198.51.100.10");
            request.addHeader("X-Forwarded-For", "203.0.113.99");
            request.addHeader(AuthHeaders.AUTHORIZATION, "Bearer " + token);
            filter.doFilterInternal(request, new MockHttpServletResponse(), chain);
        }

        verify(buckets, times(2))
                .tryConsume("rl:gen:ip:198.51.100.10", "general");
    }
}
