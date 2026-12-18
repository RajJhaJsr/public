package com.example.nfr.core;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.*;
import java.util.Objects;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
public class RequestControls extends OncePerRequestFilter {
  public static final int MAX_BODY = 1_048_576;

  @Override
  protected void doFilterInternal(
      HttpServletRequest req, HttpServletResponse res, FilterChain chain)
      throws ServletException, IOException {
    if (!java.util.Set.of("POST", "PUT", "PATCH").contains(req.getMethod())) {
      chain.doFilter(req, res);
      return;
    }
    byte[] body = req.getInputStream().readNBytes(MAX_BODY + 1);
    if (body.length > MAX_BODY) {
      res.sendError(413);
      return;
    }
    chain.doFilter(
        new HttpServletRequestWrapper(req) {
          @Override
          public ServletInputStream getInputStream() {
            var in = new ByteArrayInputStream(body);
            return new ServletInputStream() {
              public int read() {
                return in.read();
              }

              public boolean isFinished() {
                return in.available() == 0;
              }

              public boolean isReady() {
                return true;
              }

              public void setReadListener(ReadListener r) {
                throw new UnsupportedOperationException("MVC request body only");
              }
            };
          }

          @Override
          public BufferedReader getReader() {
            return new BufferedReader(
                new InputStreamReader(getInputStream(), java.nio.charset.StandardCharsets.UTF_8));
          }
        },
        res);
  }

  @Component
  public static class RateLimiter {
    private final JdbcTemplate db;
    private final TransactionTemplate tx;

    public RateLimiter(JdbcTemplate db, TransactionTemplate tx) {
      this.db = db;
      this.tx = tx;
    }

    public void acquire(String tenant) {
      long now =
          Objects.requireNonNull(
              db.queryForObject("select current_timestamp", (r, n) -> r.getTimestamp(1).getTime()));
      String bucket = tenant + ":" + (now / 60000);
      try {
        db.update(
            "insert into request_rate(bucket,used,expires_at) values(?,0,?)",
            bucket,
            new java.sql.Timestamp(now + 120000));
      } catch (org.springframework.dao.DuplicateKeyException ignored) {
      }
      if (db.update("update request_rate set used=used+1 where bucket=? and used<60", bucket) != 1)
        throw new Types.Exhausted("TENANT_REQUEST_RATE");
    }
  }
}
