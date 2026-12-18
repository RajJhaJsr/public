package com.example.nfr.core;

/** Separate migration identity: run this before production app rollout. */
public final class DatabaseMigration {
  public static void main(String[] args) {
    String url = required("NFR_MIGRATION_JDBC_URL"),
        user = required("NFR_MIGRATION_USER"),
        password = required("NFR_MIGRATION_PASSWORD");
    var result =
        org.flywaydb.core.Flyway.configure()
            .dataSource(url, user, password)
            .locations("classpath:db/migration")
            .load()
            .migrate();
    System.out.println("Applied migrations: " + result.migrationsExecuted);
  }

  private static String required(String key) {
    String value = System.getenv(key);
    if (value == null || value.isBlank()) throw new IllegalStateException("Missing " + key);
    return value;
  }
}
