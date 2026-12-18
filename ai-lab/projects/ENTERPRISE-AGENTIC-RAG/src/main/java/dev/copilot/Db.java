package dev.copilot;

import dev.copilot.Types.Scope;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

public final class Db {
  public final JdbcTemplate jdbc;
  public final boolean postgres;
  private final TransactionTemplate tx;

  public Db(DataSource ds) {
    jdbc = new JdbcTemplate(ds);
    jdbc.setQueryTimeout(10);
    tx = new TransactionTemplate(new DataSourceTransactionManager(ds));
    try (var c = ds.getConnection()) {
      postgres = c.getMetaData().getDatabaseProductName().equals("PostgreSQL");
    } catch (Exception e) {
      throw new IllegalStateException("DATABASE_UNAVAILABLE", e);
    }
  }

  public <T> T tx(Supplier<T> work) {
    return tx.execute(s -> work.get());
  }

  public <T> T scoped(Scope s, Supplier<T> work) {
    return tx(
        () -> {
          if (postgres) {
            jdbc.queryForObject("SELECT set_config('app.tenant',?,true)", String.class, s.tenant());
            jdbc.queryForObject(
                "SELECT set_config('app.principal',?,true)", String.class, s.principal());
          }
          return work.get();
        });
  }
}
