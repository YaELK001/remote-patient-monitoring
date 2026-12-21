package dev.rpm.security;

import java.io.IOException;
import java.time.Clock;
import java.util.ArrayDeque;
import java.util.Map;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.server.MimeMappings;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.boot.web.server.servlet.ConfigurableServletWebServerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.savedrequest.HttpSessionRequestCache;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.filter.OncePerRequestFilter;

@Configuration
@Profile("!demo")
@RestController
public class WebSecurity {
    @Bean
    WebServerFactoryCustomizer<ConfigurableServletWebServerFactory> moduleMimeType() {
        return factory -> {
            var mappings = new MimeMappings(MimeMappings.DEFAULT);
            mappings.add("mjs", "text/javascript");
            factory.setMimeMappings(mappings);
        };
    }

    @Bean
    BCryptPasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    InMemoryUserDetailsManager accounts(BCryptPasswordEncoder encoder,
            @Value("${RPM_OPERATOR_PASSWORD:}") String operator,
            @Value("${RPM_VIEWER_PASSWORD:}") String viewer) {
        if (operator.isBlank() || viewer.isBlank() || operator.equals(viewer)) {
            throw new IllegalStateException("Set distinct RPM_OPERATOR_PASSWORD and RPM_VIEWER_PASSWORD values");
        }
        return new InMemoryUserDetailsManager(
                User.withUsername("operator").password(encoder.encode(operator)).roles("OPERATOR").build(),
                User.withUsername("viewer").password(encoder.encode(viewer)).roles("VIEWER").build());
    }

    @Bean
    SecurityFilterChain security(HttpSecurity http, Clock clock) throws Exception {
        var cache = new HttpSessionRequestCache();
        cache.setMatchingRequestParameterName(null);
        cache.setRequestMatcher(request -> request.getMethod().equals("GET") && request.getRequestURI().equals("/"));
        var throttle = new LoginThrottle(clock);
        return http
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/login.html", "/login.css", "/login.js", "/api/v1/csrf", "/error").permitAll()
                        .requestMatchers("/actuator/**").hasRole("OPERATOR")
                        .requestMatchers(HttpMethod.POST, "/api/**").hasRole("OPERATOR")
                        .anyRequest().hasAnyRole("VIEWER", "OPERATOR"))
                .requestCache(c -> c.requestCache(cache))
                .formLogin(form -> form.loginPage("/login.html").loginProcessingUrl("/login")
                        .failureHandler((request, response, error) -> {
                            throttle.failed();
                            response.sendRedirect("/login.html?error");
                        }).permitAll())
                .logout(logout -> logout.logoutSuccessUrl("/login.html?logout"))
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint((request, response, exception) -> {
                            if (request.getRequestURI().equals("/")) {
                                response.sendRedirect("/login.html");
                            } else {
                                error(response, 401, "UNAUTHENTICATED", "Sign in to continue.");
                            }
                        })
                        .accessDeniedHandler((request, response, exception) ->
                                error(response, 403, "FORBIDDEN", "Access denied.")))
                .addFilterBefore(throttle, UsernamePasswordAuthenticationFilter.class)
                .build();
    }

    @GetMapping("/api/v1/csrf")
    Map<String, String> csrf(CsrfToken token) {
        return Map.of("csrfToken", token.getToken(), "csrfHeader", token.getHeaderName(),
                "csrfParameter", token.getParameterName());
    }

    @GetMapping("/api/v1/session")
    Map<String, String> session(Authentication user, CsrfToken token) {
        return Map.of("username", user.getName(), "role", user.getName().equals("operator") ? "OPERATOR" : "VIEWER",
                "csrfToken", token.getToken(), "csrfHeader", token.getHeaderName());
    }

    // Only fixed codes and descriptions are passed here. Never echo an input or exception.
    public static void error(HttpServletResponse response, int status, String code, String message) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json");
        response.getWriter().write("{\"code\":\"" + code + "\",\"message\":\"" + message + "\"}");
    }

    // All clients are local. Bound failed login attempts across both demo accounts.
    private static class LoginThrottle extends OncePerRequestFilter {
        private final Clock clock;
        private final ArrayDeque<Long> failures = new ArrayDeque<>();

        LoginThrottle(Clock clock) {
            this.clock = clock;
        }

        synchronized void failed() {
            failures.addLast(clock.millis());
        }

        private synchronized boolean exceeded() {
            while (!failures.isEmpty() && failures.getFirst() <= clock.millis() - 60_000) {
                failures.removeFirst();
            }
            return failures.size() >= 10;
        }

        @Override
        protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                throws ServletException, IOException {
            if (request.getMethod().equals("POST") && request.getRequestURI().equals("/login") && exceeded()) {
                error(response, 429, "RATE_LIMITED", "Too many sign-in attempts. Try again in a minute.");
                return;
            }
            chain.doFilter(request, response);
        }
    }
}
