# HiRDB dialect (experimental)

`sqlapp-core-hirdb` is a document-based implementation for **HiRDB Version 10**.
No HiRDB server or proprietary JDBC driver has been used to verify it yet.
The source baselines are the 10-00 and 10-09 SQL references and the 10-00 and
10-08 UAP guides. The implemented type limits and queried dictionary fields
were cross-checked with the 10-00 documents for the evaluation version.
Recognition of Version 10 revisions remains provisional; Version 9 and future
major versions are not selected by this module's resolver.

## Use

Add `com.sqlapp:sqlapp-core-hirdb:<sqlapp-version>` alongside sqlapp-core and
supply the JDBC driver from your licensed HiRDB installation at runtime.
This module adds only the existing sqlapp-core dependency; it neither bundles
nor downloads the proprietary driver. The command and Gradle plugin can discover
the dialect through the usual `ProductNameDialectResolver` service provider when
the module is on their runtime classpath.

The high-level entry point is the standard resolver:

```java
Dialect dialect = DialectResolver.getInstance().getDialect(connection.getMetaData());
CatalogReader reader = dialect.getCatalogReader();
reader.getSchemaReader();
```

For metadata extraction, retain the reader hierarchy:

```java
var schemaReader = dialect.getCatalogReader().getSchemaReader();
schemaReader.setSchemaName("APP");
var schemas = schemaReader.getAllFull(connection);
```

Explicit offline access is available as
`com.sqlapp.data.db.dialect.hirdb.DialectHolder.defaultDialect`.
No existing public API or configuration format is changed.

## Implemented scope

| Area | Current implementation |
| --- | --- |
| Identification | `HiRDB` product name, case-insensitive; major version 10 (or unknown version 0 for explicit resolution) |
| Identifiers | Unquoted identifiers use uppercase; double quotes preserve case; schema qualification |
| Types | SMALLINT, INTEGER, DECIMAL/NUMERIC (up to 38 digits), SMALLFLT/REAL, FLOAT/DOUBLE PRECISION, CHAR/VARCHAR, NCHAR/NVARCHAR, MCHAR/MVARCHAR, DATE, TIME, TIMESTAMP, BINARY and BLOB |
| Limits | CHAR/MCHAR 30000 bytes; VARCHAR/MVARCHAR 32000 bytes; NCHAR 15000 and NVARCHAR 16000 national characters; BINARY/BLOB up to 2147483647 bytes |
| Temporal precision | TIME has no fractional seconds; TIMESTAMP accepts only 0, 2, 4 and 6 |
| Table DDL | Basic permanent tables, defaults, NOT NULL, unnamed PRIMARY KEY, column/table CHECK, FOREIGN KEY, separate basic indexes and comments |
| Primary-key changes | `ALTER TABLE ... ADD PRIMARY KEY` / `DROP PRIMARY KEY` (without a constraint name); other ALTER TABLE changes remain unimplemented |
| Index DDL | Basic B-tree indexes, unique indexes and column order |
| View DDL | Full `definition` source, or `statement` with optional modeled column aliases |
| RD areas | Optional `Table.tableSpaceName` and `Index.tableSpaceName` generate `IN <area>`; primary-key area is retained in the `hirdb.RDAREA_NAME` constraint specific |
| Metadata | Schemas containing tables/views, permanent tables and their remarks/RD areas, columns using JDBC, basic indexes, primary keys, foreign keys, CHECK expressions with explicit source encoding, full view source |
| Basic DML | Shared sqlapp-core SELECT/INSERT/UPDATE/DELETE generators; server behavior is unverified |

Use a unique `Index` for general uniqueness. HiRDB does not have the generic
`UNIQUE (...)` table constraint: its UNIQUE CLUSTER KEY is a different physical
feature and is not generated. Primary keys cannot be assigned an SQL constraint
name; metadata retains the backing index name for inspection, and table creation
emits an unnamed PRIMARY KEY. General UNIQUE constraints are rejected rather
than translated to a cluster key.

VARCHAR/NVARCHAR and BINARY require an explicit length. National-character types
depend on server character encoding and cannot be defined on every HiRDB system
(in particular NCHAR/NVARCHAR are unavailable with utf-8/utf-8_ivs servers).
Byte-length limits cannot be validated from Java character counts without the
server encoding. Identifier and comment byte limits must be verified with the
selected server/driver encoding (identifiers: 30 bytes; comments: 255 bytes).

## Constraint configuration and recreation

The default named-constraint syntax is SQL-standard **LEADING**, matching the
documented normal `pd_constraint_name` / `PDCNSTRNTNAME` default. If the target
uses XDM/RD-compatible **TRAILING** syntax, set
`hirdb.constraintNamePosition=TRAILING`. The dialect does not change the server
or client environment. Constraint names remain optional.

HiRDB `REFERENCES` names the target table and always references its entire
primary key. It has no referenced-column list. The dialect resolves that primary
key from the Schema model and rejects non-primary, partial or reordered explicit
target columns instead of discarding them. Include the referenced table and its
primary key in the model, even when extracting a subset of tables. Supported
actions are CASCADE and RESTRICT. Virtual model relations are not emitted as
database constraints. Disabled, non-enforced, deferrable and check-pending
constraints are rejected for recreation.

CHECK source is stored as binary `SQL_CHECKS.CHK_SOURCE`. Supply
`hirdb.metadataCharset` only when reading tables with CHECK constraints; there is
no guessed default. Choose the encoding of those actual source bytes, not the
Java platform encoding. For example, **if** the source bytes are UTF-8:

```java
Dialect dialect = DialectResolver.getInstance().getDialect(
    connection.getMetaData(), Map.of("hirdb.metadataCharset", "UTF-8"));
var schemaReader = dialect.getCatalogReader().getSchemaReader();
schemaReader.setSchemaName("APP");
var schemas = schemaReader.getAllFull(connection);
```

These options use the existing dialect-option mechanism. Offline users can also
call `((HiRDB) DialectHolder.defaultDialect).withOptions(options)`. This returns a
configured copy and does not mutate the shared default. Unknown options, missing
values, invalid charsets and positions fail explicitly. Existing API signatures
and configuration formats are unchanged.

HiRDB 10-00 does not offer standalone ALTER TABLE ADD/DROP CHECK or FOREIGN KEY
operations. Generate these constraints inside CREATE TABLE. Adding foreign keys
after table creation, including a generic cyclic-foreign-key migration strategy,
is therefore not implemented. Primary-key ADD/DROP uses its dedicated factories;
general ALTER TABLE generation still fails explicitly.

## Metadata query shape and fidelity

Catalog queries are local to this module. A table set uses one `SQL_TABLES`
query, one JDBC `getColumns` call, two set-based index queries (indexes and
primary keys), one `SQL_REFERENTIAL_CONSTRAINTS` query and one `SQL_CHECKS` query
(six calls in total). The query count does
not grow per table or column. Multiple-table JDBC selections are widened and
filtered in memory, rather than narrowed to the first selected table.

`SQL_INDEX_COLINF.INDEX_ORDER` preserves key column order. Identities include
schema and table names, so equal names in different schemas remain distinct.
`SQL_VIEWS` fragments are ordered by `SOURCE_ORDER`, concatenated without
trimming or inserted separators, and retained as executable CREATE VIEW
`definition`. Missing fragments or sources that are not complete CREATE VIEW
statements fail explicitly. View source encoding and the exact JDBC product
name/version values remain real-driver verification items.

CHECK bytes are decoded with strict error handling: malformed bytes, missing or
inconsistent source lengths, blank/NUL-containing expressions, duplicate identities
and missing CHECK rows fail explicitly. The loaded constraint count is compared
with `SQL_TABLES.N_CHECK`. Check-pending flags are retained for inspection and
prevent recreation as an ordinary validated constraint. Byte-length and encoding
behavior still require verification with the actual driver.

Only basic table metadata is currently a recreation target. CHECK and foreign-key
recreation require the encoding and referenced primary-key information described
above. FIX/partitioned/
shared table attributes are retained in specifics and table recreation rejects
them. Cluster/plugin/excluded-value indexes also fail explicitly. Generic JDBC
column metadata is not a complete representation of HiRDB-specific attributes;
arrays, SYSTEM GENERATED/WITH DEFAULT, LOB placement, compression and column
recovery settings still require catalog enrichment before round-trip support.

## Remaining work before claiming server support

- General ALTER TABLE, standalone CHECK/FOREIGN KEY changes, schema/catalog DDL, sequences,
  routines, triggers, synonyms, privileges, temporary tables and PURGE/TRUNCATE.
- Cluster/plugin/partitioned indexes, advanced table storage and column attributes.
- HiRDB-specific interval conversion (YEAR TO DAY and HOUR TO SECOND), arrays,
  user-defined types, sequence/identity behavior, pagination and dummy-table SELECT.
- JDBC bulk transfer behavior, transaction guarantees, DDL rollback behavior,
  datatype literals, reserved words and byte-length boundary verification.

Unsupported registered operations and unregistered object/SQL combinations throw
an exception instead of returning an empty script. Do not treat this initial
module as a complete schema migration or backup/restore solution. The conservative
DDL transaction capability remains false pending real-server verification.

## Offline checks

Use Java 25 and the repository wrapper:

```powershell
.\gradlew.bat :sqlapp-core-hirdb:test --offline --console=plain
.\gradlew.bat :sqlapp-core-hirdb:check --offline --console=plain
```

Tests use fake JDBC metadata and documented dictionary fields. They check service
discovery, types/limits, SQL, view/constraint recreation, foreign-key target validation,
strict CHECK source decoding, multi-schema identities and a constant query count
for multiple full tables.
They do not establish compatibility with a HiRDB server.

## Evaluation installation and verification

Defer installation until the offline implementation is ready to investigate on
the evaluation server. Obtain the evaluation package directly from Hitachi;
the official evaluation page currently lists **10-00**, with **90 days from
installation**, and documents its installation requirements. Its listed operating
systems include Windows 10 and Windows Server 2019; Windows 11 is not listed for
this evaluation package. Confirm the evaluation/JDBC/JDK combination before
installation; Java 25 is the sqlapp build requirement, not a verified requirement
of the old evaluation driver. Do not redistribute the package or JDBC driver in
this repository.

1. Install into an isolated local evaluation environment. Record the product
   revision, OS, server encoding, JDBC driver version and JDK version.
2. Create a dedicated empty schema and configure its default data/index RD areas.
3. Review and manually run [evaluation-fixtures.sql](evaluation-fixtures.sql)
   in that schema. This creates objects and inserts no data; it is never run by
   a Gradle task automatically.
4. Set `HIRDB_JDBC_URL`, `HIRDB_SCHEMA`, `HIRDB_USER` and `HIRDB_PASSWORD` in the
   environment. Use the JDBC URL and driver jar documented by the installed
   product; do not commit credentials.
   The fixtures now contain a CHECK constraint: also set `HIRDB_METADATA_CHARSET`
   to the verified encoding of binary CHECK source. Optional
   `HIRDB_CONSTRAINT_NAME_POSITION` selects LEADING or TRAILING for generated DDL;
   the supplied fixture SQL uses LEADING, so execute it in a matching client session.
5. Explicitly run the read-only metadata smoke test:

```powershell
.\gradlew.bat :sqlapp-core-hirdb:hirdbIntegrationTest "-PhirdbDriverJar=<local HiRDB JDBC jar path>" --console=plain
```

`hirdbIntegrationTest` is separate from `test` and `check`, uses the selected schema,
and issues no DDL/DML. It currently checks product resolution and complete table
metadata loading. It has not been executed against a server. Review generated DDL
before performing a separate, explicitly authorized recreation test in another
empty schema. Then expand coverage to data round trips, defaults, quoted and
Japanese names, key/index order, LOBs, error propagation and transaction behavior.

## References

- [HiRDB Version 10 SQL reference, 3020-6-561-90](https://itpfdoc.hitachi.co.jp/manuals/3020/3020656190/B0656190.PDF): sections 1.1.7-1.1.8, 1.2, 1.4-1.5, 3.5, 3.7, 3.11, 3.17 and 3.20.
- [HiRDB 10-00 SQL reference, 3020-6-561](https://itpfdoc.hitachi.co.jp/manuals/3020/3020656100/B0656100.PDF): type limits, TIMESTAMP precision, section 3.5 primary-key ADD/DROP, and section 3.17 constraint syntax/name placement.
- [HiRDB Version 10 UAP guide, 3020-6-560-80](https://itpfdoc.hitachi.co.jp/manuals/3020/3020656080/B0656080.PDF): Type4 JDBC chapter and Appendix G.3 dictionary definitions (SQL_TABLES, SQL_COLUMNS, SQL_INDEXES, SQL_VIEWS, SQL_INDEX_COLINF and SQL_REFERENTIAL_CONSTRAINTS).
- [HiRDB 10-00 UAP guide, 3020-6-560](https://itpfdoc.hitachi.co.jp/manuals/3020/3020656000/B0656000.PDF): Appendix G.3 dictionary-field cross-check, including SQL_CHECKS (source/length/pending flag).
- [Official evaluation version](https://www.hitachi.co.jp/Prod/comp/soft1/hirdb/trial/index.html).

## 日本語での現状

HiRDB Version 10向けのドキュメントベース初期実装です。実機・純正JDBCドライバでの
動作確認はまだ行っていません。自動判定、基本型、基本表・主キー・索引・コメント・ビューの
SQL生成、および基本メタデータ取得を追加しています。既存APIの変更はありません。

CHECK・外部キーはCREATE TABLE内で生成でき、主キーはALTER TABLEで追加・削除できます。
外部キーの参照先表と主キーをSchemaモデルに含めてください。部分的・並べ替えた参照列は
HiRDBの構文に変換できないため拒否します。CHECK制約の取得には、バイナリの式ソースに
対応する文字コードを`hirdb.metadataCharset`で明示してください。破損した文字列への置換や
制約の欠落を許容せずエラーにします。制約名は標準の前置を既定とし、必要時に
`hirdb.constraintNamePosition=TRAILING`で後置へ切り替えられます。

一般的なALTER、CHECK・外部キーの単独追加削除、順序数生成子、ルーチン、トリガ、
HiRDB固有の間隔型、繰返し列、物理配置・列属性の完全な往復は未対応です。

通常テストはDB接続なしです。体験版はオフライン実装を進めてから導入し、専用の空スキーマに
上記SQLを手動適用し、CHECKソースの文字コードを`HIRDB_METADATA_CHARSET`に設定した後、
分離した実機確認タスクで検証します。インストールや実DBへの
接続・DDL実行は今回行っていません。
