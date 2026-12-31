package com.morningtider.spk.auth.config;

import com.morningtider.spk.auth.exception.AuthErrorCode;
import com.morningtider.spk.auth.exception.AuthException;
import com.morningtider.spk.build.entity.WorkerPoolDo.Credential;
import com.morningtider.spk.build.mapper.WorkerPoolMapper;
import com.morningtider.spk.mcp.controller.PlatformMcpController;
import jakarta.annotation.Resource;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.session.ChangeSessionIdAuthenticationStrategy;
import org.springframework.security.web.authentication.session.CompositeSessionAuthenticationStrategy;
import org.springframework.security.web.authentication.session.SessionAuthenticationStrategy;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfAuthenticationStrategy;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;

/**
 * 管理端会话认证及 CSRF 防护配置。
 */
@Configuration
public class SecurityConfiguration {

    @Value("${SPK_WORKER_PASSWORD:}")
    private String workerPassword;

    @Value("${SPK_WORKER_REGISTRATIONS:}")
    private String workerRegistrations;

    @Value("${SPK_POOL_MANAGERS:}")
    private String poolManagers;

    @Resource
    private WorkerPoolMapper pools;

    /**
     * 限定独立 Worker 凭证只用于无状态的任务领取与回传。
     *
     * @param http Spring Security 的 HTTP 配置对象
     * @return Worker 接口过滤器链
     * @throws Exception 安全配置构建失败时抛出
     */
    @Bean
    @Order(1)
    public SecurityFilterChain workerSecurity(HttpSecurity http) throws Exception {
        http.securityMatcher("/api/worker/**")
            .csrf(AbstractHttpConfigurer::disable)
            .sessionManagement(session ->
                session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .requestCache(AbstractHttpConfigurer::disable)
            .httpBasic(Customizer.withDefaults());

        InMemoryUserDetailsManager workers = new InMemoryUserDetailsManager();
        PasswordEncoder encoder =
            PasswordEncoderFactories.createDelegatingPasswordEncoder();
        if (!workerPassword.isEmpty()) {
            if (!workerPassword.matches("[0-9a-f]{64}")) {
                throw new AuthException(AuthErrorCode.INVALID_WORKER_PASSWORD);
            }
            addWorker(workers, encoder, "spk-worker", workerPassword);
        }
        Set<String> secrets = new HashSet<>();
        secrets.add(workerPassword);
        if (!workerRegistrations.isBlank()) {
            for (String registration : workerRegistrations.split(",", -1)) {
                String[] entry = registration.strip().split("=", -1);
                if (entry.length != 2 ||
                    !entry[0].matches("[a-z][a-z0-9-]{0,31}") ||
                    "spk-worker".equals(entry[0]) ||
                    entry[0].matches("wi-[0-9a-f]{20}") ||
                    workers.userExists(entry[0]) ||
                    !entry[1].matches("[0-9a-f]{64}") ||
                    !secrets.add(entry[1])) {
                    throw new AuthException(AuthErrorCode.INVALID_WORKER_REGISTRATIONS);
                }
                addWorker(workers, encoder, entry[0], entry[1]);
            }
        }
        Set<String> managers = new HashSet<>();
        if (!poolManagers.isBlank()) {
            for (String registration : poolManagers.split(",", -1)) {
                String[] entry = registration.strip().split("=", -1);
                if (entry.length != 2 ||
                    !entry[0].matches("[a-z](?:[a-z0-9-]{0,27}[a-z0-9])?") ||
                    entry[0].matches("wi-[0-9a-f]{20}") ||
                    workers.userExists(entry[0]) ||
                    !entry[1].matches("[0-9a-f]{64}") ||
                    !secrets.add(entry[1])) {
                    throw new AuthException(AuthErrorCode.INVALID_WORKER_REGISTRATIONS);
                }
                managers.add(entry[0]);
                workers.createUser(User.withUsername(entry[0])
                        .password(encoder.encode(entry[1]))
                        .roles("POOL_MANAGER")
                        .build());
            }
        }
        DaoAuthenticationProvider provider = new DaoAuthenticationProvider(name -> {
                if (!managers.isEmpty() && name.matches("wi-[0-9a-f]{20}")) {
                    Credential credential = pools.credential(name);
                    if (credential != null &&
                        managers.contains(credential.pool())) {
                        return User.withUsername(name)
                            .password(credential.passwordHash())
                            .roles("WORKER")
                            .build();
                    }
                }
                return workers.loadUserByUsername(name);
            });
        provider.setPasswordEncoder(encoder);
        return http
            .authenticationManager(new ProviderManager(provider))
            .authorizeHttpRequests(auth ->
                auth
                    .requestMatchers(HttpMethod.POST,
                        "/api/worker/builds/pool",
                        "/api/worker/builds/pool/provision")
                    .hasRole("POOL_MANAGER")
                    .requestMatchers(HttpMethod.POST,
                        "/api/worker/builds/claim",
                        "/api/worker/builds/preflight",
                        "/api/worker/builds/*/finish",
                        "/api/worker/builds/*/heartbeat",
                        "/api/worker/builds/*/execution-permit",
                        "/api/worker/builds/*/git-access",
                        "/api/worker/builds/*/script-input",
                        "/api/worker/builds/dependency-probes/claim",
                        "/api/worker/builds/dependency-probes/*/finish",
                        "/api/worker/builds/image-preparations/claim",
                        "/api/worker/builds/image-preparations/*/finish")
                    .hasRole("WORKER")
                    .anyRequest()
                    .denyAll())
            .build();
    }

    private void addWorker(InMemoryUserDetailsManager workers,
        PasswordEncoder encoder,
        String name,
        String secret) {
        workers.createUser(User.withUsername(name)
                .password(encoder.encode(secret))
                .roles("WORKER")
                .build());
    }

    /**
     * 创建平台账号认证管理器。
     *
     * @param users 数据库账号查询服务
     * @return 平台账号认证管理器
     */
    @Bean
    public AuthenticationManager accountAuthenticationManager(UserDetailsService users) {
        DaoAuthenticationProvider provider = new DaoAuthenticationProvider(users);
        provider.setPasswordEncoder(PasswordEncoderFactories.createDelegatingPasswordEncoder());
        return new ProviderManager(provider);
    }

    /**
     * 创建平台会话安全上下文存储。
     *
     * @return 会话安全上下文存储
     */
    @Bean
    public SecurityContextRepository accountSecurityContextRepository() {
        return new HttpSessionSecurityContextRepository();
    }

    /**
     * 创建登录后更新会话标识和 CSRF 令牌的策略。
     *
     * @return 登录会话策略
     */
    @Bean
    public SessionAuthenticationStrategy accountSessionAuthenticationStrategy() {
        return new CompositeSessionAuthenticationStrategy(List.of(new ChangeSessionIdAuthenticationStrategy(),
                new CsrfAuthenticationStrategy(accountCsrfTokenRepository())));
    }

    /**
     * 创建平台的 CSRF 令牌存储。
     *
     * @return Cookie 令牌存储
     */
    @Bean
    public CookieCsrfTokenRepository accountCsrfTokenRepository() {
        return CookieCsrfTokenRepository.withHttpOnlyFalse();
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
        http.securityContext(context ->
            context.securityContextRepository(accountSecurityContextRepository()))
            .csrf(csrf ->
                csrf
                    .ignoringRequestMatchers(request ->
                            "POST".equals(request.getMethod()) &&
                            "/repository".equals(request.getServletPath()))
                    .ignoringRequestMatchers(PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST,
                            PlatformMcpController.PATH),
                        PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST,
                            "/api/public/workflows/{projectId}/runs"),
                        PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST,
                            "/api/public/acceptance/{token}"),
                        PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST,
                            "/api/public/acceptance/{token}/"),
                        PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST,
                            "/api/public/channels/{token}"),
                        PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST,
                            "/api/public/channels/{token}/"))
                    .csrfTokenRepository(accountCsrfTokenRepository())
                    .csrfTokenRequestHandler(handler))
            .authorizeHttpRequests(auth ->
                auth
                    .requestMatchers(HttpMethod.POST,
                        "/api/login",
                        "/api/logout")
                    .permitAll()
                    .requestMatchers("/api/health",
                        "/api/public/**",
                        "/repository",
                        "/downloads/**",
                        "/",
                        "/index.html",
                        "/assets/**",
                        "/favicon.ico")
                    .permitAll()
                    .requestMatchers("/api/account/me",
                        "/api/account/project-space/**",
                        "/api/account/device-space",
                        "/api/account/workflow-approvals/**")
                    .authenticated()
                    .requestMatchers(HttpMethod.POST,
                        "/api/account/device-space/{deviceId}/terminal/open",
                        "/api/account/device-space/{deviceId}/terminal/exchange",
                        "/api/account/device-space/{deviceId}/terminal/close")
                    .hasRole("USER")
                    .anyRequest()
                    .hasRole("ADMIN"))
            .exceptionHandling(errors ->
                errors.authenticationEntryPoint((req, res, error) ->
                    res.sendError(401)))
            .logout(AbstractHttpConfigurer::disable);
        return http.build();
    }
}
