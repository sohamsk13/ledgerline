package com.sohamsk.ledgerline.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * The ledger console is a separate React app served by Vite on port 5173, so the browser makes
 * cross-origin calls to this API. The console origin is named explicitly rather than using a
 * wildcard: the console sends {@code X-Caller-Id} on every money-moving request, and a wildcard
 * would let any page on the internet drive this API from a visitor's browser.
 */
@Configuration
public class WebCorsConfig implements WebMvcConfigurer {

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        registry.addMapping("/api/**")
                .allowedOrigins("http://localhost:5173", "http://127.0.0.1:5173")
                .allowedMethods("GET", "POST", "OPTIONS")
                .allowedHeaders("Content-Type", "Idempotency-Key", "X-Caller-Id")
                .maxAge(3600);
    }
}
