# Published artifacts and dependency selection

sqlapp is published as a set of focused artifacts under the Maven group
`com.sqlapp`. Use the smallest combination that provides the required API and
database behavior. Keep all sqlapp artifacts on the same version unless a
release note explicitly documents another supported combination.

When changing versions, follow [Upgrading sqlapp](upgrading.md) to verify the
resolved dependency graph, Schema XML, generated SQL, and database-changing
workflows before updating a reviewed baseline.

Examples on this page use the `<sqlapp-version>` placeholder (`YOUR_SQLAPP_VERSION`
in Maven XML); replace it with a released version.

## Choose by use case

| Use case | Add these artifacts |
|---|---|
| Work only with the Schema model and shared utilities | `sqlapp-core` |
| Read metadata or generate SQL for a database | `sqlapp-core` plus one `sqlapp-core-{db}` dialect and the JDBC driver |
| Invoke file, HTML, data, or migration commands from Java | `sqlapp-command` plus the required dialect and JDBC driver |
| Run SQL and object writes from Java (experimental) | `sqlapp-jdbc` plus the required dialect and JDBC driver |
| The same in a Spring or Spring Boot application | `sqlapp-jdbc-spring`, or `sqlapp-jdbc-spring-boot-starter` |
| Use Gradle tasks | Apply `com.sqlapp.db`, then add the required dialect and JDBC driver to the task runtime classpath |
| Generate current ELK-based ER diagrams directly | `sqlapp-elk-svg` |
| Reuse sqlapp test helpers | `sqlapp-core-test` in the test configuration only |

`sqlapp-command` exposes `sqlapp-core`, `sqlapp-jdbc` and `sqlapp-elk-svg` transitively.
The Gradle plugin exposes `sqlapp-command` and includes the Access/MDB,
SQLite, DuckDB and ClickHouse dialects as implementation dependencies. Other target database dialects
must be selected by the consuming build.

## Files published for a module

Each module using the repository's Maven publication convention is built from
the Java component and publishes the same `com.sqlapp` group and project
version. A release contains:

| File | Purpose |
|---|---|
| `<artifact>-<version>.jar` | Compiled classes and runtime resources, including service descriptors |
| `<artifact>-<version>.pom` | Maven coordinates, metadata, licenses, SCM information, and transitive dependencies |
| `<artifact>-<version>-sources.jar` | Java/Groovy source attachment for IDE navigation and debugging |
| `<artifact>-<version>-javadoc.jar` | Generated API documentation attachment |
| Gradle module metadata | Gradle variants and dependency information generated with the publication |
| Signatures and repository checksums | Integrity material required by the target Maven repository |

The sources and Javadoc archives are attachments, not dependencies required at
runtime. IDEs normally download them on demand. The ordinary JAR retains
`META-INF/services` resources used for dialect and provider discovery.

The repository's Central Portal aggregation includes core, command,
`sqlapp-jdbc` and its Spring modules, test support, database dialects, renderers, and `sqlapp-gradle-plugin`. The internal
`sqlapp-core-dialect-test` integration project is deliberately excluded.

### Gradle plugin publication

The normal consumer entry point is the plugin ID:

```groovy
plugins {
    id 'com.sqlapp.db' version '<sqlapp-version>'
}
```

The plugin project defines that ID and its implementation class and also has a
Maven publication. Applying the ID through the Gradle `plugins` block lets
Gradle resolve the plugin marker and implementation. Do not replace it with an
ordinary application dependency on `sqlapp-gradle-plugin` unless developing or
embedding the plugin itself.

The plugin implementation artifact does not include every database dialect.
Add the selected dialect and JDBC driver to the consuming project's task
runtime as shown below.

### Verify downloaded contents

After a version is available in the configured repository, Maven users can
inspect its dependency graph with `dependency:tree`; Gradle users can inspect
`runtimeClasspath` with `dependencies` and `dependencyInsight`. To diagnose
service discovery or packaging, also confirm that the downloaded dialect JAR
contains its `META-INF/services` entries.

Do not use the presence of a sources or Javadoc archive as compatibility
evidence. Database-version support and real-engine verification are tracked in
the [compatibility matrix](compatibility.md).

## Common Gradle combinations

### Schema model without JDBC

```groovy
dependencies {
    implementation 'com.sqlapp:sqlapp-core:<sqlapp-version>'
}
```

This is sufficient for code that constructs, transforms, compares, or
serializes the shared Schema model without connecting to a database or asking
for database-specific SQL.

### Java API with PostgreSQL

```groovy
dependencies {
    implementation 'com.sqlapp:sqlapp-core:<sqlapp-version>'
    runtimeOnly 'com.sqlapp:sqlapp-core-postgres:<sqlapp-version>'
    runtimeOnly 'org.postgresql:postgresql:<jdbc-driver-version>'
}
```

Use `implementation` instead of `runtimeOnly` for the dialect when source code
directly imports dialect-specific classes. Keep the JDBC driver explicit even
when a dialect currently brings one transitively; this makes driver upgrades
and security maintenance visible in the consuming build.

### Command APIs with a database dialect

```groovy
dependencies {
    implementation 'com.sqlapp:sqlapp-command:<sqlapp-version>'
    runtimeOnly 'com.sqlapp:sqlapp-core-postgres:<sqlapp-version>'
    runtimeOnly 'org.postgresql:postgresql:<jdbc-driver-version>'
}
```

`sqlapp-command` already exposes the core model and ELK renderer. A direct
`sqlapp-core` declaration is unnecessary unless the build intentionally wants
to document or constrain that dependency separately.

### Gradle plugin

```groovy
plugins {
    id 'java'
    id 'com.sqlapp.db' version '<sqlapp-version>'
}

dependencies {
    runtimeOnly 'com.sqlapp:sqlapp-core-postgres:<sqlapp-version>'
    runtimeOnly 'org.postgresql:postgresql:<jdbc-driver-version>'
}
```

sqlapp tasks use the Java project's `runtimeClasspath`. For a project without
the Java plugin, configure an explicit task runtime as described in the
[Gradle plugin getting-started guide](gradle-plugin/getting-started.md).

### Test helpers

```groovy
dependencies {
    testImplementation 'com.sqlapp:sqlapp-core-test:<sqlapp-version>'
}
```

`sqlapp-core-test` exposes `sqlapp-core` to tests. Do not put it on the
application runtime classpath.

## Core and integration artifacts

| Artifact | Purpose | Important transitive sqlapp dependency |
|---|---|---|
| `sqlapp-core` | Schema model, common converters, JDBC and SQL foundations | None |
| `sqlapp-command` | File handling, HTML, data, generation, synchronization, and migration commands | `sqlapp-core`, `sqlapp-jdbc`, `sqlapp-elk-svg` |
| `sqlapp-jdbc` | [SQL client](data/sqlapp-jdbc.md) and Java schema declarations (experimental) | `sqlapp-core` |
| `sqlapp-jdbc-spring` | Spring transactions and exception translation for `sqlapp-jdbc` | `sqlapp-jdbc` |
| `sqlapp-jdbc-spring-boot-starter` | Spring Boot auto-configuration of the client | `sqlapp-jdbc-spring` |
| `sqlapp-gradle-plugin` | Plugin implementation for ID `com.sqlapp.db` | `sqlapp-command`; also includes MDB, SQLite, DuckDB and ClickHouse dialects |
| `sqlapp-elk-svg` | Current ELK-based SVG ER renderer | `sqlapp-core` |
| `sqlapp-core-test` | Shared test fixtures and utilities | `sqlapp-core` |

The Gradle plugin should normally be applied with the `plugins` block. A direct
dependency on `com.sqlapp:sqlapp-gradle-plugin` is intended for plugin
development or advanced embedding, not ordinary build configuration.

## Database dialect artifacts

Each dialect artifact supplies metadata, type, identifier, version-resolution,
and SQL behavior for its database family. It does not replace `sqlapp-core`.

The last column records the build's current runtime dependency behavior. “None”
means the consuming application must supply a suitable JDBC driver. Where a
driver is listed, declaring the application-selected driver explicitly is still
recommended.

| Database family | Artifact | Current bundled JDBC implementation dependency |
|---|---|---|
| ClickHouse | `sqlapp-core-clickhouse` | None; applications supply the ClickHouse JDBC driver; see [scope](../sqlapp-core-clickhouse/README.md) |
| IBM Db2 | `sqlapp-core-db2` | None |
| IBM Db2 for i (experimental) | `sqlapp-core-db2-i` | None; also depends on `sqlapp-core-db2`; [real-server verification pending](../sqlapp-core-db2-i/README.md) |
| IBM Db2 for z/OS (experimental) | `sqlapp-core-db2-zos` | None; also depends on `sqlapp-core-db2`; [real-server verification pending](../sqlapp-core-db2-zos/README.md) |
| Databricks | `sqlapp-core-databricks` | None; applications supply Databricks JDBC; see [scope and limits](../sqlapp-core-databricks/README.md) |
| Dr.Sum (experimental) | `sqlapp-core-drsum` | None; supply `dwodsjd4.jar` from the Dr.Sum Development Kit; [server verification pending](../sqlapp-core-drsum/README.md) |
| DuckDB | `sqlapp-core-duckdb` | None; applications supply DuckDB JDBC (`org.duckdb:duckdb_jdbc`); see [scope and limits](../sqlapp-core-duckdb/README.md) |
| Firebird | `sqlapp-core-firebird` | Jaybird |
| H2 | `sqlapp-core-h2` | None |
| HSQLDB | `sqlapp-core-hsql` | HSQLDB JDBC driver |
| HiRDB (experimental) | `sqlapp-core-hirdb` | None; supply the driver from a licensed HiRDB installation; [server verification pending](../sqlapp-core-hirdb/README.md) |
| Informix | `sqlapp-core-informix` | None |
| Microsoft Access / MDB | `sqlapp-core-mdb` | UCanAccess |
| MariaDB | `sqlapp-core-mariadb` | MariaDB Connector/J; also depends on the MySQL dialect |
| MySQL | `sqlapp-core-mysql` | MySQL Connector/J |
| Oracle Database | `sqlapp-core-oracle` | None |
| Apache Phoenix | `sqlapp-core-phoenix` | None |
| AlloyDB / AlloyDB Omni | `sqlapp-core-alloydb` | Reuses `sqlapp-core-postgres`; no additional driver; [managed-service verification pending](../sqlapp-core-alloydb/README.md) |
| Aurora PostgreSQL (experimental) | `sqlapp-core-aurora-postgres` | Reuses `sqlapp-core-postgres`; no additional driver; [Aurora execution unverified](../sqlapp-core-aurora-postgres/README.md) |
| Aurora MySQL (experimental) | `sqlapp-core-aurora-mysql` | Reuses `sqlapp-core-mysql`; no additional driver; [Aurora execution unverified](../sqlapp-core-aurora-mysql/README.md) |
| YugabyteDB YSQL | `sqlapp-core-yugabyte` | Reuses `sqlapp-core-postgres`; no additional driver |
| CockroachDB | `sqlapp-core-cockroach` | Reuses `sqlapp-core-postgres`; no additional driver |
| PostgreSQL | `sqlapp-core-postgres` | PostgreSQL JDBC driver |
| SAP HANA | `sqlapp-core-saphana` | None |
| Google Cloud Spanner | `sqlapp-core-spanner` | None |
| SQLite | `sqlapp-core-sqlite` | Xerial SQLite JDBC |
| Microsoft SQL Server | `sqlapp-core-sqlserver` | Microsoft JDBC driver; currently a preview driver coordinate |
| Sybase ASE | `sqlapp-core-sybase` | None |
| Symfoware Server (Postgres) | `sqlapp-core-postgres` | PostgreSQL JDBC identification; vendor behavior unverified |
| Vertica | `sqlapp-core-vertica` | Vertica JDBC driver |

`sqlapp-core-dialect-test` is an internal integration-test project. It is not
part of the Maven Central aggregation and should not be used as an application
dependency.

## Dependency-scope guidance

- Use `implementation` when application source imports classes from the
  artifact.
- Use `runtimeOnly` for a dialect discovered at runtime and for its JDBC driver.
- Use `testImplementation` for `sqlapp-core-test` and database drivers used
  only by tests.
- Avoid version ranges such as `+` in released builds. Pin the sqlapp version
  and JDBC driver version for reproducible schema and migration output.
- Do not add every dialect artifact to one application unless it actually
  connects to every database family. A smaller runtime reduces driver
  conflicts and makes dialect selection easier to diagnose.

## Maven example

The same PostgreSQL Java API setup in Maven is:

```xml
<dependencies>
  <dependency>
    <groupId>com.sqlapp</groupId>
    <artifactId>sqlapp-core</artifactId>
    <version>YOUR_SQLAPP_VERSION</version>
  </dependency>
  <dependency>
    <groupId>com.sqlapp</groupId>
    <artifactId>sqlapp-core-postgres</artifactId>
    <version>YOUR_SQLAPP_VERSION</version>
    <scope>runtime</scope>
  </dependency>
  <dependency>
    <groupId>org.postgresql</groupId>
    <artifactId>postgresql</artifactId>
    <version>YOUR_JDBC_DRIVER_VERSION</version>
    <scope>runtime</scope>
  </dependency>
</dependencies>
```

Maven runtime scope is appropriate only when application source does not import
dialect or driver classes directly.

See [Maven getting started](getting-started/maven.md) for a complete Java 25
POM, command API selection, dependency-tree checks, and service-discovery
considerations for packaged applications.

## Version and compatibility boundaries

Artifact presence describes packaging, not a promise that every feature is
available on every database release. Metadata catalogs, SQL syntax, bulk APIs,
and JDBC behavior vary by product version. Consult database-specific release
notes and tests before production rollout, and validate generated DDL against a
non-production instance of the target database version.

The [compatibility and verification matrix](compatibility.md) distinguishes
version-aware implementation boundaries from server versions exercised by the
repository's current integration-test suites.
