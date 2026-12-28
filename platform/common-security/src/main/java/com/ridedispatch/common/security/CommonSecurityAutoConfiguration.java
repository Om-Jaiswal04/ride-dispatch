package com.ridedispatch.common.security;

import com.ridedispatch.common.jwt.RdJwtValidators;

import java.util.List;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.security.autoconfigure.SecurityAutoConfiguration;
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration;
import org.springframework.boot.security.autoconfigure.actuate.web.servlet.ManagementWebSecurityAutoConfiguration;
import org.springframework.boot.security.autoconfigure.web.servlet.ServletWebSecurityAutoConfiguration;
import org.springframework.boot.security.oauth2.server.resource.autoconfigure.OAuth2ResourceServerAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import tools.jackson.databind.json.JsonMapper;

/**
 * Stateless JWT resource server for every servlet service:
 * <ul>
 *   <li>{@link JwtDecoder} backed by the user-service JWKS, validating issuer, audience, expiry and subject;</li>
 *   <li>a {@link SecurityFilterChain}: {@code rd.security.jwt.public-paths} are open, everything else needs a
 *       valid token; no sessions, no CSRF (no cookies are used), no form/basic login;</li>
 *   <li>method security, so role rules live next to the code: {@code @PreAuthorize("hasRole('RIDER')")};</li>
 *   <li>401/403 rendered as Problem Details; {@link AuthenticatedUser} controller parameters.</li>
 * </ul>
 * Runs before Boot's security auto-configurations so their defaults (generated password, default chain) back off.
 */
@AutoConfiguration(before = {
        SecurityAutoConfiguration.class,
        ServletWebSecurityAutoConfiguration.class,
        ManagementWebSecurityAutoConfiguration.class,
        UserDetailsServiceAutoConfiguration.class,
        OAuth2ResourceServerAutoConfiguration.class})
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@EnableConfigurationProperties(RdJwtProperties.class)
@EnableWebSecurity
@EnableMethodSecurity
public class CommonSecurityAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean(name = "rdJwtValidator")
    OAuth2TokenValidator<Jwt> rdJwtValidator(RdJwtProperties properties) {
        return RdJwtValidators.create(properties.issuer(), properties.audience());
    }

    @Bean
    @ConditionalOnMissingBean(JwtDecoder.class)
    JwtDecoder jwtDecoder(RdJwtProperties properties, OAuth2TokenValidator<Jwt> rdJwtValidator) {
        if (properties.jwkSetUri() == null) {
            throw new IllegalStateException(
                    "rd.security.jwt.jwk-set-uri must be set (or the service must define its own JwtDecoder)");
        }
        // Keys are fetched lazily on first use and cached; an unknown 'kid' triggers a refresh (key rotation).
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(properties.jwkSetUri().toString()).build();
        decoder.setJwtValidator(rdJwtValidator);
        return decoder;
    }

    @Bean
    @ConditionalOnMissingBean(SecurityFilterChain.class)
    SecurityFilterChain rdSecurityFilterChain(HttpSecurity http, RdJwtProperties properties, JsonMapper jsonMapper) {
        ProblemDetailsSecurityHandlers handlers = new ProblemDetailsSecurityHandlers(jsonMapper);
        List<String> publicPaths = properties.publicPaths();
        http
                .csrf(csrf -> csrf.disable())
                .httpBasic(basic -> basic.disable())
                .formLogin(form -> form.disable())
                .logout(logout -> logout.disable())
                .requestCache(cache -> cache.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(publicPaths.toArray(String[]::new)).permitAll()
                        .anyRequest().authenticated())
                .oauth2ResourceServer(oauth -> oauth
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(new JwtRolesAuthenticationConverter()))
                        // RFC 9728 metadata (advertised in WWW-Authenticate) must not claim mTLS-bound tokens:
                        // we don't support them, and Spring's default says we do.
                        .protectedResourceMetadata(metadata -> metadata.protectedResourceMetadataCustomizer(
                                builder -> builder.tlsClientCertificateBoundAccessTokens(false)))
                        .authenticationEntryPoint(handlers.authenticationEntryPoint())
                        .accessDeniedHandler(handlers.accessDeniedHandler()))
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint(handlers.authenticationEntryPoint())
                        .accessDeniedHandler(handlers.accessDeniedHandler()));
        return http.build();
    }

    @Bean
    WebMvcConfigurer authenticatedUserArgumentResolverConfigurer() {
        return new WebMvcConfigurer() {
            @Override
            public void addArgumentResolvers(List<HandlerMethodArgumentResolver> resolvers) {
                resolvers.add(new AuthenticatedUserArgumentResolver());
            }
        };
    }
}
