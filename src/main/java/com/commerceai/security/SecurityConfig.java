package com.commerceai.security;

import com.commerceai.order.CustomerAccounts;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.authentication.SavedRequestAwareAuthenticationSuccessHandler;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.authentication.logout.HttpStatusReturningLogoutSuccessHandler;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;

import java.nio.charset.StandardCharsets;

import static com.commerceai.MallEntryController.MERCHANT_PAGE;
import static com.commerceai.security.AccountAccessFilter.MERCHANT_API;
import static com.commerceai.security.AccountAccessFilter.PLATFORM_API;
import static com.commerceai.security.AccountAccessFilter.PLATFORM_CSRF;
import static com.commerceai.security.AccountCredentialsRepository.Access.MERCHANT;
import static com.commerceai.security.AccountCredentialsRepository.Access.PLATFORM_ADMIN;

@Configuration
public class SecurityConfig {
    private static final int PASSWORD_MAX_BYTES = 72;
    private static final String PLATFORM_LOGIN = "/api/platform/login";
    private static final String CUSTOMER_LOGIN = "/api/customer/login";
    private static final String MERCHANT_LOGIN = "/login";

    @Bean
    @Order(1)
    SecurityFilterChain platformSecurity(HttpSecurity http, AccountCredentialsRepository accounts,
                                         PasswordEncoder passwords, ObjectProvider<RedisLoginAttempts> attempts) throws Exception {
        var limit = new LoginLimitFilter(attempts, PLATFORM_LOGIN, "platform");
        return scoped(http.securityMatcher(PLATFORM_API), SessionScope.PLATFORM, accounts, passwords,
                accountUsers(accounts, PLATFORM_ADMIN))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(PLATFORM_CSRF).permitAll()
                        .anyRequest().hasRole(PLATFORM_ADMIN))
                .exceptionHandling(errors -> errors.authenticationEntryPoint(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)))
                .requestCache(cache -> cache.disable())
                .logout(logout -> logout.logoutUrl("/api/platform/logout")
                        .logoutSuccessHandler(new HttpStatusReturningLogoutSuccessHandler(HttpStatus.NO_CONTENT)))
                .formLogin(login -> login.loginProcessingUrl(PLATFORM_LOGIN)
                        .successHandler(limit.clearOnSuccess((request, response, authentication) -> response.setStatus(HttpServletResponse.SC_NO_CONTENT)))
                        .failureHandler((request, response, exception) -> response.setStatus(HttpServletResponse.SC_UNAUTHORIZED)))
                .addFilterBefore(limit, UsernamePasswordAuthenticationFilter.class)
                .build();
    }

    @Bean
    @Order(2)
    SecurityFilterChain customerSecurity(HttpSecurity http, ObjectProvider<CustomerAccounts> customers,
                                         PasswordEncoder passwords, ObjectProvider<RedisLoginAttempts> attempts) throws Exception {
        var paths = PathPatternRequestMatcher.withDefaults();
        var limit = new LoginLimitFilter(attempts, CUSTOMER_LOGIN, "customer");
        var provider = new DaoAuthenticationProvider(username -> {
            var accounts = customers.getIfAvailable();
            if (accounts == null) throw new UsernameNotFoundException("顾客账号不存在");
            return accounts.loadUserByUsername(username);
        });
        provider.setPasswordEncoder(passwords);
        var scope = SessionScope.CUSTOMER;
        return http.securityMatcher(paths.matcher("/api/customer/**"))
                .authenticationManager(new ProviderManager(provider))
                .securityContext(context -> context.securityContextRepository(scope.context()))
                .csrf(csrf -> csrf.csrfTokenRepository(scope.csrf()))
                .sessionManagement(session -> session.sessionFixation(fixation -> fixation.changeSessionId()))
                .authorizeHttpRequests(auth -> auth.requestMatchers(CustomerAccessFilter.CSRF, CustomerAccessFilter.REGISTER)
                        .permitAll().anyRequest().hasRole("CUSTOMER"))
                .exceptionHandling(errors -> errors.authenticationEntryPoint(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)))
                .requestCache(cache -> cache.disable())
                .logout(logout -> logout.logoutUrl("/api/customer/logout").invalidateHttpSession(false)
                        .logoutSuccessHandler(new HttpStatusReturningLogoutSuccessHandler(HttpStatus.NO_CONTENT)))
                .formLogin(login -> login.loginProcessingUrl(CUSTOMER_LOGIN)
                        .successHandler(limit.clearOnSuccess((request, response, authentication) -> response.setStatus(HttpServletResponse.SC_NO_CONTENT)))
                        .failureHandler((request, response, exception) -> response.setStatus(HttpServletResponse.SC_UNAUTHORIZED)))
                .addFilterBefore(limit, UsernamePasswordAuthenticationFilter.class)
                .addFilterAfter(new CustomerAccessFilter(customers), AuthorizationFilter.class)
                .build();
    }

    @Bean
    @Order(3)
    SecurityFilterChain merchantSecurity(HttpSecurity http, AccountCredentialsRepository accounts,
                                         PasswordEncoder passwords, UserDetailsService merchantUsers,
                                         ObjectProvider<RedisLoginAttempts> attempts) throws Exception {
        var limit = new LoginLimitFilter(attempts, MERCHANT_LOGIN, "merchant");
        var success = new SavedRequestAwareAuthenticationSuccessHandler();
        success.setDefaultTargetUrl(MERCHANT_PAGE);
        success.setAlwaysUseDefaultTargetUrl(true);
        return scoped(http, SessionScope.MERCHANT, accounts, passwords, merchantUsers)
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(MERCHANT_API).hasRole(MERCHANT)
                        .anyRequest().permitAll())
                .exceptionHandling(errors -> errors.defaultAuthenticationEntryPointFor(
                        new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED), MERCHANT_API))
                .logout(logout -> logout.logoutSuccessUrl(MERCHANT_PAGE + "?logout"))
                .formLogin(login -> login.loginPage(MERCHANT_PAGE)
                        .loginProcessingUrl(MERCHANT_LOGIN)
                        .successHandler(limit.clearOnSuccess(success))
                        .failureUrl(MERCHANT_PAGE + "?error")
                        .permitAll())
                .addFilterBefore(limit, UsernamePasswordAuthenticationFilter.class)
                .build();
    }

    private HttpSecurity scoped(HttpSecurity http, SessionScope scope, AccountCredentialsRepository accounts,
                                PasswordEncoder passwords, UserDetailsService users) throws Exception {
        var provider = new DaoAuthenticationProvider(users);
        provider.setPasswordEncoder(passwords);
        return http
                .authenticationManager(new ProviderManager(provider))
                .securityContext(context -> context.securityContextRepository(scope.context()))
                .csrf(csrf -> csrf.csrfTokenRepository(scope.csrf()))
                .sessionManagement(session -> session.sessionFixation(fixation -> fixation.changeSessionId()))
                .logout(logout -> logout.invalidateHttpSession(false))
                .addFilterAfter(new AccountAccessFilter(accounts, scope), AuthorizationFilter.class);
    }

    @Bean
    UserDetailsService merchantUsers(AccountCredentialsRepository accounts) {
        return accountUsers(accounts, MERCHANT);
    }

    private static UserDetailsService accountUsers(AccountCredentialsRepository accounts, String role) {
        return username -> accounts.findCredentials(username)
                .filter(account -> role.equals(account.access().role()))
                .map(account -> new AccountPrincipal(account.access(), account.passwordHash()))
                .orElseThrow(() -> new UsernameNotFoundException("登录账号不存在"));
    }

    @Bean
    PasswordEncoder passwordEncoder() {
        var delegate = PasswordEncoderFactories.createDelegatingPasswordEncoder();
        return new PasswordEncoder() {
            @Override
            public String encode(CharSequence password) {
                if (!fitsPasswordEncoding(password)) throw new IllegalArgumentException("密码超出编码长度限制");
                return delegate.encode(password);
            }

            @Override
            public boolean matches(CharSequence password, String encodedPassword) {
                return fitsPasswordEncoding(password) && delegate.matches(password, encodedPassword);
            }

            @Override
            public boolean upgradeEncoding(String encodedPassword) {
                return delegate.upgradeEncoding(encodedPassword);
            }
        };
    }

    static boolean fitsPasswordEncoding(CharSequence password) {
        return password != null && password.length() <= PASSWORD_MAX_BYTES
                && password.toString().getBytes(StandardCharsets.UTF_8).length <= PASSWORD_MAX_BYTES;
    }
}
