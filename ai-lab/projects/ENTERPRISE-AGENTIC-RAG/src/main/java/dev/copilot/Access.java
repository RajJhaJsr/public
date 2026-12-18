package dev.copilot;

import static dev.copilot.Types.*;

import java.time.Clock;
import java.util.*;

public final class Access {
  private final Db db;
  private final Clock clock;

  public Access(Db db, Clock clock) {
    this.db = db;
    this.clock = clock;
  }

  public Scope scope(Actor a) {
    enabled(a.tenant(), a.principal());
    return new Scope(
        a.tenant(),
        a.principal(),
        db.jdbc.queryForObject(
            "SELECT epoch FROM tenant_policy WHERE tenant=?", Long.class, a.tenant()),
        clock.millis());
  }

  public void enabled(String t, String p) {
    require(
        db.jdbc.queryForObject(
                "SELECT count(*) FROM principal_record WHERE tenant=? AND principal=? AND"
                    + " enabled=true",
                Integer.class,
                t,
                p)
            == 1,
        "ACCESS_DENIED");
  }

  public void current(Scope s) {
    enabled(s.tenant(), s.principal());
    require(
        db.jdbc.queryForObject(
                "SELECT epoch FROM tenant_policy WHERE tenant=?", Long.class, s.tenant())
            == s.epoch(),
        "SOURCE_OR_ACCESS_CHANGED");
  }

  public void lockCurrent(Scope s) {
    require(
        db.jdbc.queryForObject(
                "SELECT epoch FROM tenant_policy WHERE tenant=? FOR UPDATE", Long.class, s.tenant())
            == s.epoch(),
        "SOURCE_OR_ACCESS_CHANGED");
    enabled(s.tenant(), s.principal());
  }

  public void readable(Scope s, String doc) {
    enabled(s.tenant(), s.principal());
    require(
        db.jdbc.queryForObject(
                "SELECT count(*) FROM document_acl WHERE tenant=? AND document_id=? AND"
                    + " principal=?",
                Integer.class,
                s.tenant(),
                doc,
                s.principal())
            == 1,
        "ACCESS_DENIED");
  }

  public void register(String t, String p) {
    text(t, 80, "TENANT");
    text(p, 120, "PRINCIPAL");
    db.tx(
        () -> {
          if (db.jdbc.queryForObject(
                  "SELECT count(*) FROM tenant_policy WHERE tenant=?", Integer.class, t)
              == 0) db.jdbc.update("INSERT INTO tenant_policy VALUES (?,1,1)", t);
          if (db.jdbc.queryForObject(
                  "SELECT count(*) FROM principal_record WHERE tenant=? AND principal=?",
                  Integer.class,
                  t,
                  p)
              == 0) db.jdbc.update("INSERT INTO principal_record VALUES (?,?,true)", t, p);
          return null;
        });
  }

  public void replaceAcl(Actor a, String doc, List<String> readers) {
    require(a.has("ADMIN"), "ACCESS_DENIED");
    require(readers != null && readers.size() <= 100, "READERS_LIMIT");
    db.tx(
        () -> {
          db.jdbc.queryForObject(
              "SELECT epoch FROM tenant_policy WHERE tenant=? FOR UPDATE", Long.class, a.tenant());
          readable(new Scope(a.tenant(), a.principal(), 0, 0), doc);
          db.jdbc.update(
              "DELETE FROM document_acl WHERE document_id=? AND tenant=?", doc, a.tenant());
          for (String p : new HashSet<>(readers)) {
            enabled(a.tenant(), p);
            db.jdbc.update("INSERT INTO document_acl VALUES (?,?,?)", doc, a.tenant(), p);
          }
          db.jdbc.update("UPDATE tenant_policy SET epoch=epoch+1 WHERE tenant=?", a.tenant());
          return null;
        });
  }
}
