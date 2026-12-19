# Java schema declarations

[Gradle plugin](README.md) · [Task reference](task-reference.md) · [sqlapp-jdbc](../data/sqlapp-jdbc.md)

Status: experimental. `generateJavaSchema` compiles annotated Java classes to
Schema XML and to the SQL that changes your current schema to it. It connects
to no database and executes nothing: review the files, then apply the SQL as a
[versioned migration](versioned-migrations.md).

## Declare the tables

The classes are the same ones that [`sqlapp-jdbc`](../data/sqlapp-jdbc.md#writing-objects)
reads and writes, with the same naming rules. The DDL details are optional
annotation elements:

```java
@DbTable(value = "EMP", remarks = "Employees")
@DbUnique(name = "UK_EMP_CODE", properties = "code")
@DbForeignKey(name = "FK_EMP_DEPT", properties = "deptId", references = Department.class)
public class Employee {
    @DbId
    @DbGenerated(identity = true)
    private Long id;
    @DbColumn(length = 10, nullable = DbNullability.NOT_NULL)
    private String code;
    @DbColumn(length = 10, scale = 2)
    private BigDecimal salary;
    @DbColumn(scale = 6)
    private LocalDateTime hiredAt;
    private Integer deptId;
}
```

A detail that cannot be derived is an error, not a guess: a new `String` column
needs a `length`, a `BigDecimal` a `length` and `scale`, and a time or timestamp
column a `scale` with its fractional seconds digits, because the default differs
between databases. All problems are reported together. Use `@DbIndex` for
indexes, and `typeName` for a database type such as `jsonb`.

## Run the task

```groovy
plugins {
    id 'java'
    id 'com.sqlapp.db' version '<sqlapp-version>'
}

dependencies {
    implementation 'com.sqlapp:sqlapp-jdbc:<sqlapp-version>'
}

generateJavaSchema {
    classNames = ['com.example.Department', 'com.example.Employee']
    baselineFile = file('schema/current.xml')
    managedScopeFile = file('schema/managed-scope.yaml')
}
```

Export the baseline with `exportSchemaXml`. Without one, the task declares a new
database and needs to know the product:

```groovy
generateJavaSchema {
    classNames = ['com.example.Department', 'com.example.Employee']
    databaseProduct = 'PostgreSQL'
    databaseVersion = '17'
    defaultSchema = 'public'
}
```

| Output in `build/java-schema` | Content |
|---|---|
| `candidate-schema.xml` | The desired schema, usable by `generateHtmlDocs`, `diagnoseDdlRisk` and the other Schema XML tasks |
| `schema-changes.sql` | SQL from the baseline to the candidate; empty without differences |
| `managed-scope.yaml` | The objects that Java manages; commit it after the review and pass it to the next run |
| `java-schema-report.json` | Fingerprints, resolved table and column names, and notes |

Equal inputs produce the same bytes. The task never overwrites its inputs.

## What changes and what does not

- Tables, columns and other objects of the baseline that Java does not declare
  are preserved.
- A detail that Java does not state keeps its baseline value. The report notes
  where the Java type suggests something else.
- Removing a property or class drops nothing. State the drop in `dropsFile`, or
  set `completeScope = true` to drop every object of the previous
  `managedScopeFile` that is no longer declared.
- A rename is never inferred. State it in `columnRenamesFile`, the same
  [column rename declarations](column-renames.md) as for `generateDiffSql`.

```yaml
formatVersion: 1
drops:
  - kind: COLUMN      # TABLE, COLUMN, CONSTRAINT or INDEX
    schema: public    # optional when the table name is unique
    table: emp
    name: status      # not for TABLE
```

## Add what Java cannot state

`supplementFiles` takes Schema XML files with check constraints, partitions,
sequences, views, or further column details. A value that the supplement and Java
state differently is an error.

## Optional settings

| Property | Meaning |
|---|---|
| `defaultSchema` | Schema of tables that name none. Not needed when the baseline has one schema. Without a baseline it is taken as existing, while other schemas are created |
| `nameCase` | `LOWER` (default) or `UPPER`, for new names that follow the naming convention |
| `databaseProduct`, `databaseVersion` | The target, when the baseline does not name it |
| `runtimeClasspath` | Where the classes are read from; the `main` source set output is included |
| `outputDirectory` | `build/java-schema` by default |

## Java API

`GenerateJavaSchemaCommand` in `sqlapp-command` runs the same steps without
Gradle. `SchemaDeclaration` in `sqlapp-jdbc` compiles to the Schema model only:

```java
SchemaDeclarationResult result = SchemaDeclaration.builder()
    .declare(Department.class, Employee.class)
    .build()
    .compile(baseline, previousScope);
```
