package kbackup.server.web;

import kbackup.server.KBackupProperties;
import kbackup.server.service.UserService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.io.IOException;
import java.nio.file.Paths;

/** Session-cookie authentication for /api/**; hosts client downloads under /downloads/ (plan 15). */
@Configuration
public class WebConfig implements WebMvcConfigurer {
    public static final String USER_ATTR = "kbackup.userId";

    private final UserService users;
    private final KBackupProperties props;

    public WebConfig(UserService users, KBackupProperties props) {
        this.users = users;
        this.props = props;
    }

    @Override
    public void addInterceptors(InterceptorRegistry r) {
        r.addInterceptor(new HandlerInterceptor() {
            @Override
            public boolean preHandle(HttpServletRequest req, HttpServletResponse res, Object handler) throws IOException {
                String path = req.getRequestURI();
                if (path.equals("/api/login")) return true;
                HttpSession s = req.getSession(false);
                Object uid = s == null ? null : s.getAttribute(USER_ATTR);
                var u = uid == null ? java.util.Optional.<UserService.User>empty() : users.find((Long) uid);
                if (u.isEmpty()) { deny(res, 401, "not logged in"); return false; }
                UserService.User user = u.get();
                req.setAttribute("kbackup.user", user);
                if (user.mustChange() && !(path.equals("/api/me") || path.equals("/api/me/password") || path.equals("/api/logout"))) {
                    deny(res, 403, "PASSWORD_CHANGE_REQUIRED");
                    return false;
                }
                if (path.startsWith("/api/admin/") && !user.admin()) { deny(res, 403, "admin only"); return false; }
                return true;
            }
        }).addPathPatterns("/api/**");
    }

    private static void deny(HttpServletResponse res, int code, String msg) throws IOException {
        res.setStatus(code);
        res.setContentType("application/json");
        res.getWriter().write("{\"error\":\"" + msg + "\"}");
    }

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry r) {
        r.addResourceHandler("/downloads/**").addResourceLocations(Paths.get(props.getDownloadsDir()).toAbsolutePath().toUri().toString());
    }
}
