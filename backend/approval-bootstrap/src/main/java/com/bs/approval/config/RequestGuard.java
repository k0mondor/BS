package com.bs.approval.config;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.util.Set;
import org.springframework.dao.DataAccessException;
import org.springframework.web.filter.OncePerRequestFilter;

/** 写请求检查来源；数据库故障返回 503，不能误报为密码错误。 */
final class RequestGuard extends OncePerRequestFilter {
    private final Set<String> origins;
    RequestGuard(Set<String> origins) { this.origins = Set.copyOf(origins); }
    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String origin = request.getHeader("Origin");
        if (!Set.of("GET", "HEAD", "OPTIONS").contains(request.getMethod())
                && origin != null && !origins.contains(origin)) {
            response.sendError(403);
            return;
        }
        response.setHeader("Cache-Control", "no-store");
        try { chain.doFilter(request, response); }
        catch (DataAccessException failure) { response.sendError(503); }
    }
}
