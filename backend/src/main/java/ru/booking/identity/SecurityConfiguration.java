package ru.booking.identity;

import tools.jackson.databind.ObjectMapper;
import ru.booking.ApiProblem;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.http.MediaType;

@Configuration
public class SecurityConfiguration {
    @Bean
    SecurityFilterChain apiSecurity(HttpSecurity http, JwtAuthenticationFilter jwtFilter, ObjectMapper json) throws Exception {
        return http.csrf(csrf -> csrf.disable())
                .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(request -> {
                            String path = request.getRequestURI();
                            return path.startsWith("/api/v1/auth/") || path.startsWith("/api/v1/public/")
                                    || path.startsWith("/api/v1/integration/") || path.startsWith("/mock-crm/");
                        }).permitAll()
                        .anyRequest().authenticated())
                .exceptionHandling(errors -> errors.authenticationEntryPoint((request, response, exception) -> {
                    String message = request.getRequestURI().startsWith("/api/v1/public/")
                            && request.getRequestURI().endsWith("/bookings")
                            ? "Войдите в аккаунт, чтобы подтвердить бронь."
                            : "Для этого действия необходимо войти в аккаунт.";
                    response.setStatus(HttpStatus.UNAUTHORIZED.value());
                    response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
                    json.writeValue(response.getOutputStream(), ApiProblem.of(HttpStatus.UNAUTHORIZED, message));
                }))
                .httpBasic(basic -> basic.disable())
                .formLogin(form -> form.disable())
                .addFilterBefore(jwtFilter, UsernamePasswordAuthenticationFilter.class)
                .build();
    }
}
