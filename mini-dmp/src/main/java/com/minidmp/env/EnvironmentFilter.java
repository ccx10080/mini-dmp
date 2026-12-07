package com.minidmp.env;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * 从请求头 X-DMP-Env 解析当前激活环境（DEV / TEST / PROD）并绑定到线程上下文。
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class EnvironmentFilter extends OncePerRequestFilter {

    public static final String HEADER_ENV = "X-DMP-Env";

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {
        try {
            String envHeader = request.getHeader(HEADER_ENV);
            EnvironmentContext.setEnv(envHeader);
            response.setHeader(HEADER_ENV, EnvironmentContext.currentEnv());
            filterChain.doFilter(request, response);
        } finally {
            EnvironmentContext.clear();
        }
    }
}
