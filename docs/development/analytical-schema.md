# Analytical database schema metadata

The shared Schema model carries optional constraint enforcement, anonymous nested
types and table storage metadata. These values participate in XML, cloning,
equality and schema differences. Existing XML without these attributes continues
to read with unspecified values, and unspecified values are omitted on write.
Older sqlapp versions are not guaranteed to understand the new attributes.

## Constraint enforcement

`Constraint.getEnforced()` returns a nullable `Boolean`: `true` means the database
enforces the constraint, `false` means it is informational, and `null` means
unknown or unspecified. This is independent of `enable` and `deferrability`.
It does not claim that existing data has been validated or that an optimizer may
trust the constraint. Do not infer enforcement from a key declaration alone.

Databricks PK/FK readers set `enforced=false`. Databricks SQL generation rejects
an explicitly enforced PK/FK or an explicitly non-enforced CHECK. Existing
`databricks.enforced` specifics remain accepted when generating SQL; conflicting
common and legacy values fail. Shared constraint factories reject non-enforced
constraints unless a dialect implements their semantics.

## Anonymous nested types

`AbstractColumn.getTypeStructure()` optionally describes a recursive anonymous
type. It is separate from named schema `Type` objects and from the original
`dataTypeName`. Scalar leaf names retain native spelling; this is not an automatic
cross-vendor type conversion facility.

```java
TypeStructure payloadType = TypeStructure.struct(List.of(
    new TypeStructure.Field("tags", TypeStructure.list(TypeStructure.scalar("VARCHAR"))),
    new TypeStructure.Field("scores", TypeStructure.array(TypeStructure.scalar("INTEGER"), 3))));
Column payload = new Column("payload")
    .setDataType(DataType.OTHER)
    .setTypeStructure(payloadType);
```

The immutable structure supports `SCALAR`, variable-length `LIST`, fixed-length
`ARRAY`, `MAP`, ordered `STRUCT` fields and named `UNION` alternatives. Fields can
carry nullable `Boolean` nullability; `null` means unknown. Duplicate field names,
invalid argument counts and nonpositive fixed cardinalities fail. Use the factory
methods for ordinary construction; lists are copied defensively.

XML uses the optional `typeStructure` attribute with a compact metadata notation.
Scalar names and field names are double quoted, and embedded quotes are doubled.
`TypeStructure.parse()` reads exactly the notation emitted by `toString()`;
that notation is not executable SQL. Nested parsing is limited to 128 levels.
The original `dataTypeName` remains available for native recreation.
Existing JDBC and bulk value transports still use `dataTypeName`; retain it when
transporting nested values. The structure alone does not add a new row-value codec.

Databricks maps its variable-length ARRAY to `LIST`. DuckDB distinguishes `T[]`
and `T[n]` and preserves MAP, STRUCT and UNION members. Their column readers add
structure to nested types. Their SQL builders can generate supported types from
structure alone, or preserve an existing native type name after checking that it
agrees with the structure. When editing a type, update or clear the native type
name as well. Databricks rejects fixed ARRAY and UNION; DuckDB rejects explicit
nested field nullability because its nested type syntax cannot represent it.
Unsupported scalar generation fails rather than emitting arbitrary SQL.
Other shared SQL builders require a dialect implementation for type structures.
DuckDB also rejects a structured DDL type that conflicts with a concrete scalar
`dataType` or its `arrayDimension`. The existing exact INTERVAL array representation
remains supported.


ClickHouse 24.8+ maps Array, Map and named Tuple to LIST, MAP and STRUCT. Its SQL
builder generates these shapes from the shared structure and rejects conflicting
native names, concrete scalar data types and legacy array dimensions. Use OTHER
and nullable=false for complex columns. Scalar leaves retain native wrappers,
Enum labels, precision and time zones. Positional tuples and specialized types
remain native expressions; their field names or union tags are not invented.
Fixed ARRAY, named UNION and explicit field nullability are rejected in structural
generation; use a native Nullable leaf for nullable tuple fields. Keep the native
type name for the existing JDBC/RowBinary value codec, and clear a table's complete
definition when regenerating from edited column structures. Reading adds no SQL
queries. The 24.8 and 25.8 Docker suites verify native/XML/model recreation.
ClickHouse column ALTER also handles structure changes through the same type
renderer and contradiction checks. Update or clear the native type name with the
edited structure. For a deliberate modeled diff of read tables, clear the complete
definition on both snapshots. ALTER applies the database's conversion rules;
the generator does not check that conversions are lossless, and separate column
operations do not form one transaction. Tests widen Array/Map/Tuple element types
and verify the original values on both supported baselines.

ClickHouse INSERT_ROWS also accepts typed native values, using one INSERT with a
SELECT/UNION ALL branch per row. Each branch keeps the column-aware native reader
expression, preserving Variant/Dynamic tags and aggregate states. The input table
must retain native type names and a bounded collection of typed rows, such as the
ones obtained through the JDBC read projection. Generated/excluded columns are
omitted; empty row groups, missing native type names and mismatched binary type
headers fail explicitly. Evaluate the shared template through the existing API:

```java
var node = dialect.createSqlFactoryRegistry()
    .createSqlNodes(table, SqlType.INSERT_ROWS).getFirst();
var handler = new JdbcHandler(node);
handler.setDialect(dialect);
handler.execute(connection, table.getRows());
```

This is one statement, without automatic chunking, retry or added transaction
guarantees. Use BulkInsertResolver for large or streaming copies. Both ClickHouse
baselines compare complete RowBinary rows, including NULL, empty containers,
invalid UTF-8, FixedString padding, nanosecond timestamps and generated columns.

## Table storage

The optional `Table` properties have separate meanings:

| Property | Meaning |
| --- | --- |
| `storageManagement` | `MANAGED` or `EXTERNAL`; unspecified remains unknown |
| `tableFormat` | Table format such as Delta or Iceberg |
| `fileFormat` | File format such as Parquet or ORC |
| `storageLocation` | Native storage URI/path; not a credential container |

```java
Table events = new Table("events")
    .setStorageManagement("EXTERNAL")
    .setTableFormat("DELTA")
    .setStorageLocation("s3://example-data/events");
events.getColumns().add(new Column("id").setDataType(DataType.BIGINT));
```

These properties do not replace `TableType`, `TableDataStoreType`, tablespaces or
partitioning. Vendor-specific tuning remains in `Specifics`. In particular,
Phoenix salting, column families, WAL settings and transaction providers are not
reinterpreted as generic distribution or clustering.

Databricks readers populate management and format from table metadata and location
from the already fetched complete DDL. No metadata queries are added. Complete
`definition` remains authoritative during Databricks creation: clear it before
requesting generation from edited model components. This also applies to edits of
nested types and constraints. Original vendor specifics are retained for table
format/type compatibility; conflicts with explicit common values fail.

Model-based Databricks creation defaults to managed Delta when storage is
unspecified. External creation requires both explicit external management and a
location. Unsupported formats/options require complete native DDL. A single
Databricks USING format cannot express both table and file format properties.
Storage changes through shared automatic ALTER fail and require explicit reviewed
DDL. Shared CREATE factories reject storage metadata until the dialect implements
it, preventing silent omission.

The Databricks changes preserve existing resolver/version boundaries (the table
reader baseline remains Runtime 10.4 LTS+, with existing gates for key constraints).
DuckDB structure reading uses existing native type metadata and adds no new catalog
column or resolver/version requirement. Complete native definitions remain the
fallback for unsupported combinations.

## Physical layout

Physical clustering, node distribution and partition transforms are independent
optional metadata. They do not create indexes or reinterpret Phoenix salting.
Unset layout properties preserve the previous output and existing XML defaults.

```java
Table events = new Table("events");
events.getColumns().add(new Column("customer_id").setDataType(DataType.BIGINT));
events.getColumns().add(new Column("event_time").setDataType(DataType.TIMESTAMP));
events.setClustering(Clustering.byColumns("customer_id"));
```

For Vertica, the same table can additionally use distribution and a partition
expression:

```java
events.setDistribution(Distribution.hash("customer_id"));
events.setPartitioning(new Partitioning()
    .setExpression("date_trunc('day', event_time)"));
```

The example illustrates separate settings; a target dialect may prohibit their
combination. In particular, Databricks liquid clustering cannot coexist with
partitioning. Expression syntax belongs to the target dialect and is not
translated automatically between databases.

The clustering model has `EXPLICIT`, `AUTO` and `NONE` modes and optional `LIQUID`
or `SORTED` method metadata. The common case is `Clustering.byColumns(...)`;
advanced callers can choose `Clustering.automatic()`, `Clustering.none()` or an
expression instead of column keys. `Distribution.hash(...)` expresses hash keys,
while `Distribution.replicated()` requests replication. The model can also retain
`ROUND_ROBIN`, `AUTO`, `NONE` and `EXPRESSION` distribution types. A native
segmentation expression requires `EXPRESSION`, not a guessed hash key list.
Optional `bucketCount` is positive and valid only with hash distribution; it is
not Phoenix SALT_BUCKETS. Current generators reject bucket counts they cannot
represent.

Keys resolve against the owning Table columns; missing or duplicate keys fail.
Layout objects have one owner. Clone them before attaching them to another
owner. XML, cloning and differences retain key sequence, sort direction, methods,
modes and expressions. Reordering keys is a difference even when their set is
unchanged. Existing reference-column collections retain their previous comparison
behavior outside these new layout objects.

`Partitioning.getExpression()` is an alternative to the existing partition type
and column-key representation. It preserves a complete native partition key
expression, including date transforms or bucketing syntax where supported.
Combining it with partition type or column keys fails. Named ranges, partition
counts and subpartition options are not inferred from an expression. The shared
model does not invent a portable transformation language or infer column
references from arbitrary native SQL.

Databricks reads clustering from the already fetched CREATE definition. Simple
keys become column references; nested/native keys that cannot be represented as
ordinary columns remain an expression. Model-based creation supports explicit
liquid clustering from Runtime 13.3 LTS and automatic clustering when the resolved
Runtime identity proves 15.4 or later. Conservative profiles without that evidence
reject automatic creation. NONE omits the clustering clause on CREATE. Native
expressions and unsupported formats continue to require complete DDL. See the
[Databricks clustering syntax](https://docs.databricks.com/aws/en/sql/language-manual/sql-ref-syntax-ddl-cluster-by).

Vertica model-based creation supports explicit sorted clustering as ORDER BY,
hash/native-expression distribution as SEGMENTED BY ... ALL NODES, replication
as UNSEGMENTED ALL NODES, and a native PARTITION BY expression. CREATE TABLE
sorting accepts ascending column keys only; sort expressions, descending order
and null-order modifiers fail. See the [Vertica CREATE TABLE syntax](https://docs.vertica.com/26.1.x/en/sql-reference/statements/create-statements/create-table/).
Table readers move
the existing partition-expression metadata into the common model while retaining
legacy specifics. Projection readers retain known segmentation expressions in
`Projection.getDistribution()`; an unsegmented flag alone is not interpreted as
replication or placement on all nodes. Full projection recreation still uses the
complete native definition. Existing catalog queries and supported version
boundaries remain unchanged. See
[Vertica partitioning and segmentation](https://docs.vertica.com/24.2.x/en/admin/partitioning-tables/partitioning-and-segmentation/).

Shared CREATE and CREATE_TEMPORARY factories reject layout settings that a dialect has not implemented.
Automatic ALTER rejects changes to clustering, distribution or partition
expressions rather than silently omitting them. Complete native `definition`
retains its existing priority over supplemental layout metadata: edit/review the
native DDL or clear it before requesting supported model-based table generation.
These changes introduce no module dependency or database connection requirement.
Partition maintenance policy and the compatibility of legacy partition ALTER
paths are tracked separately in [TODO](TODO.md#partition-policy-and-existing-alter-behavior).


## Verification

Regression tests cover unspecified/true/false enforcement, XML/clone/differences,
nested quoted names and cardinalities, native-name conflicts, generated type SQL,
Databricks storage validation and unsupported automatic ALTER. Existing DuckDB
module tests use embedded databases; Databricks and Phoenix unit tests do not
establish real-server compatibility. External database integration tests require
separate authorization.
