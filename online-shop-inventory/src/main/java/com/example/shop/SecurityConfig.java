package com.example.shop;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;

@Configuration
public class SecurityConfig {

    @Bean
    UserDetailsService users(
            @Value("${spring.security.user.name:admin}") String adminUser,
            @Value("${spring.security.user.password:shop123}") String adminPass) {
        var admin = User.withUsername(adminUser).password("{noop}" + adminPass).roles("ADMIN", "USER").build();
        var customer = User.withUsername("customer").password("{noop}customer123").roles("CUSTOMER").build();
        return new InMemoryUserDetailsManager(admin, customer);
    }

    @Bean
    SecurityFilterChain security(HttpSecurity http) throws Exception {
        AuthorizationManager<RequestAuthorizationContext> adminOrUser = (authSupplier, context) -> {
            Authentication auth = authSupplier.get();
            boolean allowed = auth != null
                && auth.isAuthenticated()
                && !(auth instanceof AnonymousAuthenticationToken)
                && auth.getAuthorities().stream().noneMatch(g -> "ROLE_CUSTOMER".equals(g.getAuthority()));
            return new AuthorizationDecision(allowed);
        };

        return http
            .authorizeHttpRequests(a -> a
                .requestMatchers("/style.css", "/error").permitAll()
                .requestMatchers(
                    "/",
                    "/products/new", "/products/*/edit", "/products/*/stock", "/products/*/restock",
                    "/inventory", "/dead-stock/**", "/reports",
                    "/returns/*/approve", "/returns/*/reject", "/returns/*/verify", "/returns/*/refund"
                ).access(adminOrUser)
                .anyRequest().authenticated())
            .formLogin(f -> f
                .loginPage("/login")
                .successHandler((req, res, auth) -> {
                    boolean isCustomer = auth.getAuthorities().stream()
                        .anyMatch(g -> "ROLE_CUSTOMER".equals(g.getAuthority()));
                    res.sendRedirect(isCustomer ? "/shop" : "/");
                })
                .permitAll())
            .logout(l -> l.logoutSuccessUrl("/login?logout"))
            .build();
    }
}
