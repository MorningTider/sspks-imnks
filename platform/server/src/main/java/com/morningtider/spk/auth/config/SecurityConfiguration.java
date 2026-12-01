package com.morningtider.spk.auth.config;

import com.morningtider.spk.common.component.PlatformErrorCode;
import com.morningtider.spk.common.component.ServiceException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;

/**
 * 管理端会话认证及 CSRF 防护配置。
 */
@Configuration
public class SecurityConfiguration {

    @Value("${platform.admin-user}")
    private String username;

    @Value("${platform.admin-password}")
    private String password;

    @Value("${SPK_WORKER_PASSWORD:}")
    private String workerPassword;

    /**
     * 限定独立 Worker 凭证只用于无状态的任务领取与回传。
     *
     * @param http Spring Security 的 HTTP 配置对象
     * @return Worker 接口过滤器链
     * @throws Exception 安全配置构建失败时抛出
     */
    @Bean
    @Order(1)
    public SecurityFilterChain workerSecurity(
        HttpSecurity http
    ) throws Exception {
        http.securityMatcher("/api/worker/**")
            .csrf(AbstractHttpConfigurer::disable)
            .sessionManagement(session ->
                session.sessionCreationPolicy(SessionCreationPolicy.STATELESS)
            )
            .requestCache(AbstractHttpConfigurer::disable)
            .httpBasic(Customizer.withDefaults());

        InMemoryUserDetailsManager workers = new InMemoryUserDetailsManager();
        PasswordEncoder encoder =
            PasswordEncoderFactories.createDelegatingPasswordEncoder();
        if (!workerPassword.isEmpty()) {
            if (!workerPassword.matches("[0-9a-f]{64}")) {
                throw new ServiceException(
                    PlatformErrorCode.INVALID_WORKER_PASSWORD
                );
            }
            workers.createUser(
                User.withUsername("spk-worker")
                    .password(encoder.encode(workerPassword))
                    .roles("WORKER")
                    .build()
            );
        }
        DaoAuthenticationProvider provider = new DaoAuthenticationProvider(
            workers
        );
        provider.setPasswordEncoder(encoder);
        return http
            .authenticationManager(new ProviderManager(provider))
            .authorizeHttpRequests(auth ->
                auth
                    .requestMatchers(
                        HttpMethod.POST,
                        "/api/worker/builds/claim",
                        "/api/worker/builds/*/finish"
                    )
                    .hasRole("WORKER")
                    .anyRequest()
                    .denyAll()
            )
            .build();
    }

    /**
     * 从部署配置初始化管理员账号。
     *
     * @return 供 Spring Security 使用的管理员账号存储
     * @throws ServiceException 管理员密码长度不符合要求时抛出
     */
    @Bean
    public InMemoryUserDetailsManager users() {
        if (password.length() < 12) {
            throw new ServiceException(
                PlatformErrorCode.INVALID_ADMIN_PASSWORD
            );
        }

        UserDetails administrator = User.withUsername(username)
            .password(
                PasswordEncoderFactories.createDelegatingPasswordEncoder().encode(
                    password
                )
            )
            .roles("ADMIN")
            .build();
        return new InMemoryUserDetailsManager(administrator);
    }

    /**
     * 配置公开接口、管理员会话认证及 CSRF 防护。
     *
     * @param http Spring Security 的 HTTP 配置对象
     * @return 平台使用的安全过滤器链
     * @throws Exception 安全配置构建失败时抛出
     */
    @Bean
    public SecurityFilterChain security(HttpSecurity http) throws Exception {
        CsrfTokenRequestAttributeHandler handler =
            new CsrfTokenRequestAttributeHandler();
        http.csrf(csrf ->
            csrf
                .csrfTokenRepository(
                    CookieCsrfTokenRepository.withHttpOnlyFalse()
                )
                .csrfTokenRequestHandler(handler)
        )
            .authorizeHttpRequests(auth ->
                auth
                    .requestMatchers(
                        "/api/health",
                        "/api/public/**",
                        "/repository",
                        "/downloads/**",
                        "/",
                        "/index.html",
                        "/assets/**",
                        "/favicon.ico"
                    )
                    .permitAll()
                    .anyRequest()
                    .hasRole("ADMIN")
            )
            .formLogin(form ->
                form
                    .loginProcessingUrl("/api/login")
                    .successHandler((req, res, auth) -> res.setStatus(204))
                    .failureHandler((req, res, error) -> res.sendError(401))
            )
            .exceptionHandling(errors ->
                errors.authenticationEntryPoint((req, res, error) ->
                    res.sendError(401)
                )
            )
            .logout(logout ->
                logout
                    .logoutUrl("/api/logout")
                    .logoutSuccessHandler((req, res, auth) ->
                        res.setStatus(204)
                    )
            );
        return http.build();
    }
}
