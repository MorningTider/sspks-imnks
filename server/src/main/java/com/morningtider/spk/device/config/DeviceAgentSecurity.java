package com.morningtider.spk.device.config;

import com.morningtider.spk.device.component.AgentCredential;
import com.morningtider.spk.device.mapper.DeviceAgentMapper;
import jakarta.annotation.Resource;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Collections;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.cloud.CloudPlatform;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;

/**
 * 设备上报不接受浏览器会话。核对 TLS、正文上限和绑定关系后才交给 MVC 解析。
 */
@Configuration
public class DeviceAgentSecurity {

    public static final String PROOF = "sspks.agent.proof";

    @Resource
    private DeviceAgentMapper records;

    @Value("${SPK_AGENT_HTTPS_PROXY_IP:}")
    private String tlsProxy;

    @Resource
    private Environment environment;

    private boolean directPeer;

    /**
     * 允许配对、心跳、换密和单独受控的测试验收，独立于管理员与 Worker 的权限。
     *
     * @param http Spring Security 配置
     * @return 只读设备上报安全链
     * @throws Exception 配置错误时抛出
     */
    @Bean
    @Order(2)
    public SecurityFilterChain agentSecurity(HttpSecurity http) throws Exception {
        // 经容器改写后无法单独确认连接对端或真实 TLS 状态，仅拒绝 Agent 请求。
        String strategy = environment.getProperty("server.forward-headers-strategy");
        directPeer =
            (strategy == null
                ? CloudPlatform.getActive(environment) == null
                : "none".equalsIgnoreCase(strategy)) &&
            !environment.containsProperty("server.tomcat.remoteip.remote-ip-header") &&
            !environment.containsProperty("server.tomcat.remoteip.protocol-header");
        PathPatternRequestMatcher.Builder paths =
            PathPatternRequestMatcher.withDefaults();
        return http
            .securityMatcher("/api/device-agent/**")
            .sessionManagement(session ->
                session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .csrf(AbstractHttpConfigurer::disable)
            .requestCache(AbstractHttpConfigurer::disable)
            .logout(AbstractHttpConfigurer::disable)
            .authorizeHttpRequests(auth ->
                auth
                    .requestMatchers(paths.matcher(HttpMethod.POST,
                            "/api/device-agent/{id}/pair"))
                    .access((authentication, context) ->
                        new AuthorizationDecision(authorized(context.getRequest(),
                                context.getVariables().get("id"),
                                true)))
                    .requestMatchers(paths.matcher(HttpMethod.POST,
                            "/api/device-agent/{id}/rotate"),
                        paths.matcher(HttpMethod.POST,
                            "/api/device-agent/{id}/report"),
                        paths.matcher(HttpMethod.POST,
                            "/api/device-agent/{id}/acceptance"))
                    .access((authentication, context) ->
                        new AuthorizationDecision(authorized(context.getRequest(),
                                context.getVariables().get("id"),
                                false)))
                    .anyRequest()
                    .denyAll())
            .exceptionHandling(errors ->
                errors.authenticationEntryPoint((req, res, e) ->
                    res.sendError(401)))
            .build();
    }

    private boolean authorized(HttpServletRequest request,
        String id,
        boolean pairing) {
        if (!directPeer) return false;
        boolean secure =
            request.isSecure() ||
            (!tlsProxy.isBlank() &&
                tlsProxy.equals(request.getRemoteAddr()) &&
                List.of("https").equals(Collections.list(request.getHeaders("X-Forwarded-Proto"))));
        String auth = request.getHeader(HttpHeaders.AUTHORIZATION);
        long length = request.getContentLengthLong();
        if (!secure ||
            id == null ||
            length <= 0 ||
            length > 2 * 1024 * 1024 ||
            auth == null ||
            !auth.matches("Bearer " + (pairing ? "pair_" : "agent_") + "[A-Za-z0-9_-]{43}")) return false;
        String digest = AgentCredential.digest(auth.substring(7));
        if (!records.valid(id, pairing, digest, System.currentTimeMillis())) return false;
        request.setAttribute(PROOF, digest);
        return true;
    }
}
