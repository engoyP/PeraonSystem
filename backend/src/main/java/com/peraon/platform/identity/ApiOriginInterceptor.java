package com.peraon.platform.identity;

import com.peraon.platform.core.HttpError;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.net.URI;
import java.util.Set;

@Configuration
class ApiOriginInterceptor implements WebMvcConfigurer {
    private static final Set<String> SAFE = Set.of("GET", "HEAD", "OPTIONS");

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new HandlerInterceptor() {
            @Override
            public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
                response.setHeader("Cache-Control", "no-store");
                if (SAFE.contains(request.getMethod())) {
                    return true;
                }
                String fetchSite = request.getHeader("Sec-Fetch-Site");
                if (fetchSite != null && !fetchSite.equals("same-origin") && !fetchSite.equals("none")) {
                    throw HttpError.forbidden();
                }
                String origin = request.getHeader("Origin");
                if (origin != null && !sameOrigin(request, origin)) {
                    throw HttpError.forbidden();
                }
                return true;
            }
        }).addPathPatterns("/api/**");
    }

    private static boolean sameOrigin(HttpServletRequest request, String origin) {
        try {
            URI candidate = URI.create(origin);
            URI server = URI.create(request.getRequestURL().toString());
            return server.getScheme().equalsIgnoreCase(candidate.getScheme())
                && server.getHost().equalsIgnoreCase(candidate.getHost())
                && effectivePort(server) == effectivePort(candidate);
        } catch (IllegalArgumentException failure) {
            return false;
        }
    }

    private static int effectivePort(URI uri) {
        return uri.getPort() < 0 ? (uri.getScheme().equalsIgnoreCase("https") ? 443 : 80) : uri.getPort();
    }
}
