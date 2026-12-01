package com.tanti.movie_recommendation_system.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class WebMvcConfig implements WebMvcConfigurer {

    private final IndexAuthInterceptor indexAuth;

    public WebMvcConfig(IndexAuthInterceptor indexAuth) {
        this.indexAuth = indexAuth;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(indexAuth).addPathPatterns("/api/v1/index/**");
    }
}
