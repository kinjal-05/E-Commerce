package com.apigateway.security;

import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authentication.ReactiveAuthenticationManager;
import org.springframework.security.config.web.server.SecurityWebFiltersOrder;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.web.server.SecurityWebFilterChain;
import org.springframework.security.web.server.authentication.AuthenticationWebFilter;

@Configuration
@RequiredArgsConstructor
public class SecurityConfig {

	private final JwtService jwtService;

	@Bean
	public SecurityWebFilterChain securityWebFilterChain(ServerHttpSecurity http) {

		AuthenticationWebFilter jwtAuthFilter = new AuthenticationWebFilter(jwtReactiveAuthenticationManager());
		jwtAuthFilter.setServerAuthenticationConverter( new JwtServerAuthenticationConverter(jwtService));

		http.csrf(csrfSpec -> csrfSpec.disable()).authorizeExchange(exchanges -> exchanges
						.pathMatchers("/api/auth/v1/register", "/api/auth/v1/login", "/api/auth/v1/refresh-token", "/notifications/v1/**")
						.permitAll().pathMatchers("/api/auth/v1/me/**", "/api/payments/v1/createOrder/**", "/api/orders/v1/create/**")
						.authenticated().pathMatchers("/api/auth/v1/users/**").hasRole("ADMIN")
						.pathMatchers("/api/inventory/v1/all/**", "/api/categories/v1/creatCategory/**",
								"/api/categories/v1/getById/**", "/api/categories/v1/updateById/**",
								"/api/categories/v1/deleteById/**", "/api/products/v1/addProducts/**",
								"/api/products/v1/updateById/**", "/api/products/v1/deleteById/**", "/api/products/v1/getProductById/**",
								"/api/product-images/v1/product/**", "/api/product-images/v1/updateimage/**",
								"/api/product-images/v1/deleteimage/**", "/api/orders/v1/all/**")
						.hasRole("ADMIN").pathMatchers("/api/categories/v1/getAllCategories/**").authenticated().anyExchange()
						.authenticated()).addFilterAt(jwtAuthFilter, SecurityWebFiltersOrder.AUTHENTICATION).httpBasic(httpBasicSpec -> httpBasicSpec.disable());

		return http.build();
	}

	@Bean
	public ReactiveAuthenticationManager jwtReactiveAuthenticationManager() {
		return new JwtReactiveAuthenticationManager(jwtService);
	}

}
