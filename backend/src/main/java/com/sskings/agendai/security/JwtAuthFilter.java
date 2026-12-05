package com.sskings.agendai.security;

import com.sskings.agendai.user.User;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Autentica pelo cabeçalho "Authorization: Bearer". Carrega o usuário do banco a cada requisição: token de versão
 * antiga (troca de senha), de sessão encerrada (sair, lista de aparelhos) ou de usuário que não existe mais não
 * autentica.
 */
public class JwtAuthFilter extends OncePerRequestFilter {

    private final JwtService jwt;
    private final SessionCheck sessions;

    public JwtAuthFilter(JwtService jwt, SessionCheck sessions) {
        this.jwt = jwt;
        this.sessions = sessions;
    }

    /** A conta do token, só se a sessão dele é dela e segue ativa (3.5h1; implementada em auth, dona das sessões). */
    public interface SessionCheck {
        Optional<User> userOf(UUID sessionId, UUID userId);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String header = request.getHeader("Authorization");
        if (header != null && header.startsWith("Bearer ")) {
            JwtService.Claims claims = jwt.validate(header.substring(7).trim());
            if (claims != null) {
                try {
                    sessions.userOf(claims.sessionId(), claims.userId())
                            .filter(u -> u.getTokenVersion() == claims.version())
                            .ifPresent(u -> {
                                var auth = new UsernamePasswordAuthenticationToken(u, null, List.of(new SimpleGrantedAuthority("ROLE_USER")));
                                auth.setDetails(claims.sessionId());   // CurrentUser.sessionId()
                                SecurityContextHolder.getContext().setAuthentication(auth);
                            });
                } catch (org.springframework.transaction.CannotCreateTransactionException e) {
                    // pool sem conexão a tempo: aqui é filtro (o GlobalExceptionHandler não alcança) — 503, não 500
                    response.setStatus(503);
                    response.setContentType("application/json");
                    response.getWriter().write("{\"status\":503,\"message\":\"Busy, try again\",\"errors\":null}");
                    return;
                }
            }
        }
        chain.doFilter(request, response);
    }
}
