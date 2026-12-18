package cl.nexoresidencial.auth;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.springframework.context.annotation.*;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextHolderFilter;
import org.springframework.security.web.csrf.HttpSessionCsrfTokenRepository;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

@Configuration
@EnableScheduling
class SecurityConfig {
    @Bean BCryptPasswordEncoder encoder() { return new BCryptPasswordEncoder(11); }
    @Bean HttpSessionSecurityContextRepository sessions() { return new HttpSessionSecurityContextRepository(); }

    // No se genera la cuenta predeterminada de Spring.
    @Bean org.springframework.security.core.userdetails.UserDetailsService users() {
        return name -> { throw new org.springframework.security.core.userdetails.UsernameNotFoundException("Acceso mediante sesión"); };
    }

    static void error(HttpServletResponse response, int code, String message) throws IOException {
        response.setStatus(code);
        response.setCharacterEncoding(StandardCharsets.UTF_8);
        response.setContentType("application/json");
        response.getWriter().write("{\"message\":\"" + message + "\"}");
    }

    @Bean SecurityFilterChain chain(HttpSecurity http, Accounts accounts,
            HttpSessionSecurityContextRepository sessions) throws Exception {
        var csrf = new HttpSessionCsrfTokenRepository();
        return http.securityContext(c -> c.securityContextRepository(sessions))
            .csrf(c -> c.csrfTokenRepository(csrf))
            .requestCache(c -> c.disable()).logout(c -> c.disable())
            .authorizeHttpRequests(a -> a
                .requestMatchers("/api/v1/auth/csrf","/api/v1/auth/login","/api/v1/auth/recuperar",
                    "/api/v1/auth/restablecer","/api/v1/salud").permitAll()
                .requestMatchers("/api/**").authenticated().anyRequest().permitAll())
            .exceptionHandling(e -> e
                .authenticationEntryPoint((r,s,x) -> error(s,401,"Inicia sesión para continuar."))
                .accessDeniedHandler((r,s,x) -> error(s,403,"Acceso denegado o sesión vencida. Actualiza la página.")))
            .addFilterAfter(new OncePerRequestFilter() {
                @Override protected void doFilterInternal(HttpServletRequest req,HttpServletResponse res,
                        FilterChain chain) throws ServletException, IOException {
                    var session = req.getSession(false);
                    var auth = SecurityContextHolder.getContext().getAuthentication();
                    if (session != null && auth != null && auth.getPrincipal() instanceof Long id
                            && req.getRequestURI().startsWith("/api/")
                            && accounts.findById(id).filter(u -> u.activo && Long.valueOf(u.version)
                                .equals(session.getAttribute("version"))).isEmpty()) {
                        session.invalidate();
                        SecurityContextHolder.clearContext();
                        error(res,401,"Vuelve a iniciar sesión.");
                        return;
                    }
                    chain.doFilter(req,res);
                }
            }, SecurityContextHolderFilter.class).build();
    }
}
