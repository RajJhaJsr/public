package dev.copilot;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.util.Set;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Explicit non-simple header prevents browser cross-site mutations, including the local Basic demo.
 */
@Component
public final class RequestBoundary extends OncePerRequestFilter {
  @Override
  protected void doFilterInternal(
      HttpServletRequest req, HttpServletResponse res, FilterChain chain)
      throws ServletException, IOException {
    if (Set.of("POST", "PUT", "PATCH", "DELETE").contains(req.getMethod())) {
      if (!"1".equals(req.getHeader("X-Copilot-Request"))) {
        res.sendError(403);
        return;
      }
      if (!req.getMethod().equals("DELETE")
          && (req.getContentLengthLong() < 0 || req.getContentLengthLong() > 14000000)) {
        res.sendError(req.getContentLengthLong() < 0 ? 411 : 413);
        return;
      }
    }
    chain.doFilter(req, res);
  }
}
