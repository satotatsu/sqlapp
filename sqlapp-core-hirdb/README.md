# HiRDB dialect (experimental)

`sqlapp-core-hirdb` is a document-based implementation for **HiRDB Version 10**.
The local HiRDB 10-00 evaluation server and its 10-00 Type4 JDBC driver have
verified a limited dedicated-table scenario on Java 25. This is not complete
server compatibility coverage.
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
| Types | SMALLINT, INTEGER, DECIMAL/NUMERIC (up to 38 digits), SMALLFLT/REAL, FLOAT/DOUBLE PRECISION, CHAR/VARCHAR, NCHAR/NVARCHAR, MCHAR/MVARCHAR, DATE, TIME, TIMESTAMP, BINARY, BLOB, INTERVAL YEAR TO DAY and HOUR TO SECOND |
| Limits | CHAR/MCHAR 30000 bytes; VARCHAR/MVARCHAR 32000 bytes; NCHAR 15000 and NVARCHAR 16000 national characters; BINARY/BLOB up to 2147483647 bytes |
| Temporal precision | TIME has no fractional seconds; TIMESTAMP accepts only 0, 2, 4 and 6 |
| Table DDL | Basic permanent tables, defaults, NOT NULL, unnamed PRIMARY KEY, column/table CHECK, FOREIGN KEY, separate basic indexes and comments |
| Table changes | Diff-based ADD/DROP columns, rename table/column, widening supported character/binary lengths, SET/DROP DEFAULT, indexes, comments and unnamed primary-key ADD/DROP; unsupported differences fail explicitly |
| Sequences | CREATE/DROP and set-based dictionary reading; native LOG INTERVAL, public usage and RD area; current value/restart is unavailable |
| Stored definitions | Procedure/function/trigger readers retain complete executable CREATE definitions; function parameters are also modeled for signature-qualified DROP, including overloads |
| Other DDL | CREATE/DROP SCHEMA AUTHORIZATION and PURGE TABLE; DROP SCHEMA intrinsically removes schema contents |
| Index DDL | Basic B-tree indexes; normal, UNIQUE and PRIMARY CLUSTER KEY inside CREATE TABLE; MASTER.IXXML plugin indexes with RD area and plugin settings |
| View DDL | Full `definition` source, or `statement` with optional modeled column aliases |
| RD areas | Optional `Table.tableSpaceName` and `Index.tableSpaceName` generate `IN <area>`; primary-key area is retained in the `hirdb.RDAREA_NAME` constraint specific |
| Metadata | Schemas containing tables/views, permanent tables and their remarks/RD areas, columns using JDBC, basic indexes, primary keys, foreign keys, CHECK expressions with explicit source encoding, full view source |
| Basic DML | Shared sqlapp-core SELECT/INSERT/UPDATE/DELETE generators; server behavior is unverified |

Use a unique `Index` for general uniqueness. HiRDB does not have the generic
`UNIQUE (...)` table constraint: its UNIQUE CLUSTER KEY is a different physical
feature and must be modeled explicitly with `IndexType.Clustered`. Primary keys cannot be assigned an SQL constraint
name; metadata retains the backing index name for inspection, and table creation
emits an unnamed PRIMARY KEY. General UNIQUE constraints are rejected rather
than translated to a cluster key. Model normal/unique cluster keys as `Index`
with `indexType=Clustered`; model a primary cluster key as the primary
`UniqueConstraint` with that index type. Only one cluster key is allowed per table.
The dictionary's generated cluster index name is retained for inspection; CREATE
does not emit it because HiRDB assigns the backing name. Standalone CREATE/DROP
INDEX and primary-key ALTER operations reject cluster keys. They must be recreated
with the table, rather than silently changed to ordinary indexes. Diff-based
ALTER can change an existing non-primary cluster key's uniqueness using
`CHANGE CLUSTER KEY [UNIQUE]`. HiRDB requires an empty table; the server enforces
this condition, and generation never purges data to satisfy it. Key column/order,
RD-area and primary-cluster-key changes remain explicitly unsupported.

Model an IXXML index with `IndexType.Xml`, one ascending XML column and an explicit
LOB RD area in `tableSpaceName`. Its plugin type is `MASTER.IXXML`;
`hirdb.INDEX_TYPE_OWNER` and `hirdb.INDEX_TYPE_NAME` preserve the catalog identity.
Optional `hirdb.PLUGIN_DESCRIPTION` holds the plugin option text and is emitted as
an escaped SQL string. Other plugin types and partial-structure XML indexes are
not translated into IXXML indexes. The target LOB area must have sufficient space,
an assigned buffer and be available for this plugin index; a sample index's
occupied RD area cannot simply be reused by a second index.

HiRDB's `MASTER.XML` maps to `DataType.SQLXML`. The old driver reports all abstract
types as `ADT`; one additional set-based SQL_COLUMNS query resolves XML columns
by their actual owner/type. Unknown abstract types and unsupported column plugin
options fail explicitly. XML text literals use `XMLPARSE(DOCUMENT ...)` and must
have an encoding declaration compatible with the server. XML JDBC transfer uses typed XMLSERIALIZE/XMLPARSE hooks. Configure the actual
server charset; limits above 32000 bytes select bounded BINARY transport as
described below. Generated XMLPARSE expressions preserve whitespace.

Function metadata joins SQL_ROUTINE_PARAMS by schema and specific name in one
query. Ordered arguments, length/scale, qualified UDT identities and character
sets are retained in addition to the full CREATE definition. DROP uses those
types, preserves overload identity and supports PUBLIC functions. Missing or
duplicate parameters fail explicitly. `hirdb.parameterCount` records the verified
catalog count, including zero. Source-only legacy models need modeled arguments
or an explicitly verified zero count before DROP. Array signatures remain
unsupported. No WITH PROGRAM clause is added to invalidate dependent programs.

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
other table changes use the restricted diff-based ALTER implementation above.

## Metadata query shape and fidelity

Catalog queries are local to this module. A table set uses one `SQL_TABLES`
query, one JDBC `getColumns` call, two set-based index queries (indexes and
primary keys), one `SQL_REFERENTIAL_CONSTRAINTS` query and one `SQL_CHECKS` query
plus one set-based column-type/array-bound query (seven calls for a nonempty table set). The query count does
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
above. Basic FIX and single-server SHARE FIX table definitions are supported;
single-column numeric range partitions are supported. Other partition schemes and plugin indexes
also fail explicitly. Basic NULL-exclusion indexes are supported. Generic JDBC
column metadata is not a complete representation of HiRDB-specific attributes;
Native defaults, SYSTEM GENERATED dates/times, suppression, compression and
single-area BLOB placement/recovery are enriched by the existing column-set query.
Partitioned and nested LOB placement is implemented as detailed below; reserved/update-only columns and character-set DDL remain unsupported.

## Remaining work before claiming server support

The authoritative fixed baseline is [BACKLOG.md](BACKLOG.md). The table below
is historical context and is superseded by that list and later verification.

| Remaining area | Status / limitation |
| --- | --- |
| General ALTER | Dynamic HASH RD-area append is implemented; numeric RANGE split/merge has an explicit destructive planning API (execution requires Advanced High Availability). Nullability/type changes, cluster column/order changes and table rebuilding remain unimplemented. Standalone CHECK/FK changes have no corresponding 10-00 ALTER syntax. |
| Temporary tables | GLOBAL TEMPORARY TABLE, basic primary keys and B-tree indexes, lifetime metadata and recreation are implemented. COMMIT/ROLLBACK and session lifetime were verified using a dedicated temporary RD area. CHECK/FK/cluster definitions and specialized table kinds remain unsupported. |
| Physical metadata | Basic FIX/SHARE FIX definitions, numeric range partitions, table/index physical options, native defaults, generated dates/times, column suppression/compression and single-area BLOB placement are implemented. HASH1 and numeric range tables with explicitly placed B-tree partitions are supported; mixed/matrix and partitioned LOB layouts are document-tested as detailed below; reserved/update-only columns and character-set DDL remain unsupported. |
| Indexes | Other plugins and partial-structure XML remain unsupported. Divided B-tree indexes retain ordered RD-area placement. |
| Routine/type metadata | Attribute UDTs, qualified UDT columns and source-backed member methods are implemented. Inherited types and direct BLOB attribute placement are supported; ambiguous nested UDT allocation paths, array function DROP signatures and external runtime variants remain unsupported or unverified. |
| Sequences / SELECT | Current values/restart and a reliable dummy-table SELECT remain unavailable; no guessed query is emitted. |
| Administration | Explicit table privileges support bulk reading and GRANT/REVOKE. User DBA/SCHEMA and RD-area privileges are implemented as detailed below; catalog administration, delegation, role and synonym operations remain unimplemented. |
| Data transfer | Selected scalar batch and BLOB byte-array transfers were verified. Bounded array/XML JDBC transfer is implemented as detailed below; interval JDBC transfer through typed CAST hooks is verified below; native bulk loading and warning cases remain unverified or unsupported. CREATE/DROP TABLE survive rollback on 10-00. |
| Boundaries | Non-ASCII sources/identifiers, server byte lengths, reserved words and other Version 10 revisions require further tests. |

Procedure parameters now share the function parameter decoder and are fetched in
one joined query. IN, OUT and INOUT directions and callable outputs were verified
on 10-00, as were CHECK/FK recreation, rejection of invalid rows and DELETE CASCADE.

One-dimensional repeating columns use `Column.arrayDimension=1`, lower bound 1
and inclusive upper bound 2..30000 (a native array-bound convention). CREATE,
batched bound extraction and element access were verified on 10-00. Scalar
constraints, unsupported element types and multidimensional shapes are rejected.
Java arrays/collections produce `ARRAY[...]` literals; empty arrays produce NULL.
Growing bounds generate `ALTER TABLE ... CHANGE ... ARRAY[n]`; shrinking is rejected.
Literal-based insertion and bound growth from 3 to 5 elements were also verified
on 10-00, including insertion and retrieval of the fifth element after ALTER.

`HiRDB.createSqlBuilder()` now returns `HiRDBSqlBuilder`, adding `limit(rows)`,
`limit(rows, offset)` and `offset(rows)`. Limits are validated before appending.
LIMIT 0, ordered LIMIT/OFFSET and LIMIT ALL OFFSET were verified on 10-00.
These are additive APIs; procedure arguments and repeating-column bounds now
appear in extracted Schema models. No shared-core API or dependency changed.

Unsupported registered operations and unregistered object/SQL combinations throw
an exception instead of returning an empty script. Do not treat this initial
module as a complete schema migration or backup/restore solution. The conservative
DDL transaction capability remains false; CREATE/DROP TABLE were verified to survive rollback on 10-00.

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

### Verified local trial scope (2026-12-12)

The installed trial accepts the documented Type4 URL
`jdbc:hitachi:hirdb://DBID=22200,DBHOST=localhost` with `pdjdbc4.jar`.
The dedicated-table integration scenario verifies CREATE, ADD column, widening
VARCHAR, column metadata including INTERVAL HOUR TO SECOND, native interval
literal INSERT, PURGE and DROP. DML/metadata transactions are explicitly ended
before the next DDL operation.
The 10-00 Type4 driver rejects direct interval parameter preparation with
`KFPJ70003-E` (SQL type 111). A DECIMAL parameter cast also cannot be assigned
to the interval column. The decimal interval codec is document-based; generic
JDBC interval transfer is not verified/supported by this trial driver. Literal
SQL generation was verified separately and does not establish binding support.
Dedicated objects also verify normal/UNIQUE/PRIMARY cluster keys, including
descending order, uniqueness flags and RD area preservation. INTEGER, SMALLINT
and DECIMAL(18,0) sequences are read, dropped, recreated and issue 7 then 10.
An argument-bearing SQL procedure and function, and a row trigger, are read,
dropped, recreated and executed; the procedure's INSERT fires the recreated
trigger, and the function returns its calculated value. These sources are ASCII;
the test's explicit UTF-8 decoder does not verify the server's non-ASCII encoding.
Dictionary CHAR padding and parenthesized sequence DECIMAL precision are handled.
The fixture creates triggers before dependent procedures and drops procedures
first; it does not invalidate other programs with WITH PROGRAM.

USER1-wide metadata extraction, including XML_TBL and SI_IDX, now passes. A
dedicated IXXML index is created, read, dropped and recreated with its SAMECASE
option; a matching-encoding XML document is inserted and queried with XMLEXISTS.
Cluster uniqueness is toggled in both directions; duplicates are rejected in
unique mode and accepted in nonunique mode, and changes on nonempty tables are
rejected by the server. Catalog-derived DROP is verified for INTEGER/VARCHAR
overloads and a zero-argument function. Sequence current values remain unavailable.
The tests do not modify existing sample tables.

With explicit authorization for dedicated test objects, set `HIRDB_ALLOW_DDL=true`
and select the dedicated-object tests:

For the XML index test also set `HIRDB_XML_INDEX_RDAREA` to a dedicated, empty, sufficiently
large LOB RD area with a buffer assignment, and `HIRDB_XML_ENCODING` to the server's
XML encoding (the standard local trial was verified with `Shift_JIS`). The local
verification temporarily created a separate LOB area using the installed sample's
20000-segment allocation and an existing 8KB buffer; it did not resize sample areas.
These administrative storage operations are not automated by the test task.
The separate compressed-XML-column test needs `HIRDB_XML_ENCODING` but no dedicated index RD area.

```powershell
.\gradlew.bat :sqlapp-core-hirdb:hirdbIntegrationTest `
  --tests '*HiRDBObjectsIntegrationTest' `
  --tests '*createsAltersReadsAndDropsOnlyDedicatedTable' `
  '-PhirdbDriverJar=<installed pdjdbc4.jar path>' --console=plain
```

Only `SQLAPP_HIRDB_*` test objects in `HIRDB_SCHEMA` are created and cleaned up.
An existing object with the same name causes CREATE to fail and is never dropped.
Without this environment flag the DDL tests are skipped. The schema-wide smoke
test reads metadata only and still rejects unsupported plugin types.
Keep credentials in environment variables. Trial tests remain outside ordinary
`test`/`check` and need the driver supplied explicitly.

### Installation reference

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
and its read-only smoke tests issue no DDL/DML; dedicated DDL tests additionally
require explicit opt-in. Product resolution, metadata loading and the dedicated
scenarios above have been executed against 10-00. Review generated DDL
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

HiRDB Version 10向けの実装です。2026-12-12にローカル体験版10-00と純正Type4 JDBC
ドライバで接続と専用表の作成・列追加・VARCHAR拡張・メタデータ取得・PURGE・削除を
確認しました。全面的な実機検証は未完了です。既存APIの破壊的変更はありません。
期間型のネイティブリテラルによるINSERTも確認しました。ただし10-00のType4ドライバは
期間型の直接パラメータバインドを拒否します。期間型の一般的なJDBC転送は未対応です。

CHECK・外部キーはCREATE TABLE内で生成でき、主キーはALTER TABLEで追加・削除できます。
外部キーの参照先表と主キーをSchemaモデルに含めてください。部分的・並べ替えた参照列は
HiRDBの構文に変換できないため拒否します。CHECK制約の取得には、バイナリの式ソースに
対応する文字コードを`hirdb.metadataCharset`で明示してください。破損した文字列への置換や
制約の欠落を許容せずエラーにします。制約名は標準の前置を既定とし、必要時に
`hirdb.constraintNamePosition=TRAILING`で後置へ切り替えられます。

差分ベースの限定的なALTER、スキーマDDL、順序数生成子の定義、ルーチン・トリガの
完全なCREATE定義の取得・再生成、HiRDB固有の間隔型を追加しました。順序数生成子の現在値、
CHECK・外部キーの単独追加削除、物理配置・列属性の完全な往復は未対応です。
通常・UNIQUE・PRIMARYクラスタキーは`IndexType.Clustered`でモデル化し、表のCREATE内に
生成します。列順・降順・一意性・RDエリアを保持した実機再生成を確認しました。空表では非PRIMARY
クラスタキーの一意性を単独で切替可能です。列の入替などは未対応です。INTEGER・SMALLINT・DECIMALシーケンス、引数付き手続き・関数、
行トリガも取得→削除→再生成→実行を確認しました。ソースはASCIIで検証しており、非ASCIIの
文字コードは別途確認が必要です。関数の汎用DROPはカタログから一括取得した引数型で生成し、
オーバーロードと引数なし関数も実機確認済みです。配列シグネチャは未対応です。
XMLプラグイン索引`SI_IDX`を含むUSER1全体の取得も成功しました。専用IXXML索引は設定保持・
再生成と、XML文書の挿入・XMLEXISTS検索を検証しました。XML列は`DataType.SQLXML`として
解決します。実機テストには`HIRDB_XML_INDEX_RDAREA`と`HIRDB_XML_ENCODING`も必要です。

通常テストはDB接続なしです。実機テストは別タスクです。専用オブジェクトの作成・変更・削除には
追加で`HIRDB_ALLOW_DDL=true`を設定し、上記の専用テストメソッドを選択してください。
既存の同名表があれば停止し、削除しません。CHECK取得時の文字コード指定も引き続き必要です。

今回の追加では、手続きのIN／OUT／INOUT引数と出力値、1次元繰返し列の取得・再生成・
要素参照、LIMIT／OFFSET、CHECK・外部キーの再生成と違反拒否・CASCADEを10-00で確認しました。
配列リテラルによる挿入と上限3→5への拡張、拡張後の第5要素の挿入・取得も実機確認済みです。
一時表は`TableType.Temporary`で作成・取得・再生成できます。COMMIT時の動作は
`hirdb.TMP_COMMIT_ROWS=D`（既定DELETE）／`P`（PRESERVE）で指定します。
両定義の実機再生成と、専用RDエリアを使ったデータ寿命を確認済みです。
DELETEのCOMMIT時消去、PRESERVEのCOMMIT後保持、ROLLBACK、
セッション間分離、切断後消去を確認しました。
一時表の基本主キー・通常／UNIQUE索引にも対応しました。明示RDエリア、
CHECK・外部キー・クラスタキーは拒否し、ALTERも拒否します。
未対応範囲は上記の一覧を参照してください。JDBC配列転送の対応範囲は末尾の追記を参照してください。

The preceding 10-00 regression run passed 44 selected real-database tests (one additional capacity test skipped),
including the temporary-table data-lifetime test.
It excluded XML index creation because its dedicated LOB area had already been
removed; the schema-wide read-only test still included the existing SI_IDX.
Post-test catalog checks found zero SQLAPP_HIRDB_* tables, routines, sequences
and triggers in the test schema; SI_IDX remained MASTER.IXXML in SILOB11.
The preceding offline module check passed 108 tests. SQLAPP_HIRDB_TEMP and its dedicated
32MB file system are intentionally retained for subsequent temporary-data tests.

## Temporary tables (10-00)

Use the usual table CREATE entry point with `tableType=Temporary`. The optional
`hirdb.TMP_COMMIT_ROWS` specific accepts `D` (default, DELETE ROWS) or `P`
(PRESERVE ROWS). Invalid values and lifetime attributes on permanent tables fail.
The existing table-set query reads both BASE TABLE and GLOBAL TEMPORARY entries,
preserving the native lifetime in the Schema model without additional queries.
Basic CREATE, full metadata extraction, DROP and recreation were verified for
both lifetimes. The shared-core API and dependencies are unchanged.

Basic primary keys and B-tree indexes (including UNIQUE and NULL exclusion) are
supported. Explicit RD areas, CHECK/FK/cluster definitions, BLOB and abstract-type
temporary columns are outside this implementation. Temporary-table ALTER is rejected (10-00 does
not support ALTER TABLE on temporary tables). Specialized non-file table kinds
are still rejected rather than downgraded to permanent tables.

The initial data-access attempt failed with KFPA19704-E (NO_RDAREA).
An administrator subsequently created SQLAPP_HIRDB_TEMP in a dedicated 32MB
file system, using the existing 4KB buffer without changing server configuration.
INSERT, DELETE-on-COMMIT, PRESERVE-after-COMMIT, rollback, session isolation and
disappearance after session closure were then verified on 10-00.
To run this test with a suitable temporary-table RD area, explicitly set
`HIRDB_ALLOW_TEMPORARY_DATA=true` and select
`*temporaryTablesRespectCommitLifetime`. This prerequisite is separate from
`HIRDB_ALLOW_DDL`. Without it, that data test is skipped, while
`*temporaryTablesRecreateWithBothLifetimes` still verifies DDL and metadata.

View recreation with modeled column aliases and complete source readback was
also executed on 10-00, including a SELECT from the recreated view.

## NULL-exclusion indexes (10-00)

Set `index.specifics["hirdb.EXCEPT_VALUES"]` to `Y` on a basic B-tree index.
The usual CREATE factory emits one NULL per indexed column in
`EXCEPT VALUES (NULL, ...)`. The owning table must contain the indexed columns;
NOT NULL and repeating columns are rejected. XML/plugin and cluster-key NULL
exclusion are not implemented. This is a native index property, not a generic
WHERE predicate. Invalid flag values fail explicitly.

The existing set-based index query preserves the exclusion flag and checks
completeness against `COLUMN_COUNT`. `hirdb.N_EXCEPT_VALUES=1` denotes one
excluded key tuple, even for a multicolumn index. Other counts fail. No per-index
query or shared-core API/dependency was added. A two-column index was created,
read, dropped and recreated on 10-00; NULL-only and partially NULL row queries
returned the expected rows. Physical index-page contents were not inspected.

NULLキー除外索引の取得・DDL生成・実機再生成にも対応しました。
`hirdb.EXCEPT_VALUES=Y`を指定すると索引列ごとのNULLを生成します。
除外キー組の数は列数とは別で、`(NULL,NULL)`も`N_EXCEPT_VALUES=1`です。
NOT NULL列・繰返し列、プラグイン・クラスタキーとの組合せは拒否します。

A local preparation script is available under the ignored
`.tmp/hirdb-temp-storage` directory for the outstanding temporary-data test.
It creates only SQLAPP_HIRDB_TEMP in a dedicated 32MB file system using the
existing 4KB default buffer; it does not edit server configuration. It refuses
to reinitialize an existing file and records native results in prepare.log.
Windows Administrator execution is required; sandbox escalation alone does not
provide that token. The paired cleanup script removes only that RD area and
leaves file deletion until after catalog verification. The data test now also
checks rollback, session isolation and disappearance after session closure.

Lifetime tests explicitly disable JDBC auto-commit. With auto-commit enabled,
DELETE ROWS takes effect after INSERT itself. Data sessions are closed before
the metadata session drops the tables: 10-00 rejects DROP of an in-use PRESERVE
table with KFPA19523-E even from the session that used it. An intermediate failed
test left one dedicated table; it was removed after its session closed. The
corrected lifetime test cleans up without that error. The dedicated RD area is
retained for further tests; cleanup.ps1 is available when it is no longer needed.

Temporary primary keys are generated inside CREATE TABLE; standalone ADD/DROP
is rejected. Ordinary tables cannot reference a temporary table's primary key.
Temporary indexes use the shared Index model and the existing bulk metadata
query; they have no explicit RD area. Create indexes before the data session
uses a PRESERVE table. Round-trip tests on 10-00 cover a descending composite
UNIQUE index, a NULL-exclusion index and an unnamed primary key, followed by
duplicate rejection and committed-row retrieval. Data sessions close before DROP.
No public API, dependency or additional metadata query was introduced.

## Physical table and index definitions (10-00)

The ordinary CREATE factories now retain these optional native settings:

| Schema setting | Native definition / limits |
| --- | --- |
| `table.specifics["hirdb.FIX_TABLE"]=F` | CREATE FIX TABLE; also FIX GLOBAL TEMPORARY TABLE |
| `table.specifics["hirdb.FREE_AREA"]`, `hirdb.FREE_PAGE` | PCTFREE=(page percentage 0..99, segment percentage 0..50); specify both |
| `table.specifics["hirdb.ENQ_RESOURCE_SIZE"]` | P: LOCK PAGE; R: LOCK ROW; rejected on temporary tables, where native SQL ignores it |
| `table.compression=true`, `compressionType="SUPPRESS DECIMAL"` | SUPPRESS DECIMAL on a non-FIX table |
| Index or primary-key `hirdb.FREE_AREA` | PCTFREE=0..99 |
| Index or primary-key `hirdb.SPLIT_OPT=U` | UNBALANCED SPLIT |

FIX columns must explicitly be NOT NULL in the input Schema: the generator does
not silently change nullable columns. Variable character, binary/LOB/abstract
and repeating columns are rejected for FIX. FIX-table ALTER remains unimplemented.
Only SUPPRESS DECIMAL is accepted as table compression; unsupported compression
modes and malformed percentages fail explicitly. XML/plugin physical options
are not inferred from B-tree settings. Shared and partitioned tables still fail.

The existing SQL_TABLES and index-set queries retain these attributes, including
the backing indexes of PRIMARY KEY, CLUSTER KEY and PRIMARY CLUSTER KEY. No
additional per-object queries were introduced. Exported Schema models now retain
physical specifics and use the shared compression fields for SUPPRESS DECIMAL;
there is no new public API, configuration format or module dependency.

Real 10-00 tests recreate five table variants (permanent FIX, temporary FIX,
PCTFREE, LOCK PAGE and SUPPRESS DECIMAL), a basic UNIQUE index and three key
variants, then verify inserted values. Catalog values and executable recreation
are verified; physical compression ratios, page packing and concurrent lock
behavior are not measured.

The scalar JDBC test uses sqlapp JdbcTypeHandler binding and reading, not only
direct driver setters. It covers Japanese text and an apostrophe, a 38-digit
DECIMAL with 12 fractional digits, TIMESTAMP(6), binary bytes and NULLs. Two-row
batch counts must be 1 or SUCCESS_NO_INFO with no warnings. A later batch's
duplicate-key failure propagates and rollback leaves only the committed rows.
This is scoped DML evidence, not a guarantee of native bulk or DDL transactions.

今回のまとめ対応では、FIX表・FIX一時表、表のPCTFREE／排他単位／DECIMAL抑制、
通常索引・主キー・クラスタキーのPCTFREE／UNBALANCED SPLITを実装・実機確認しました。
JDBCバッチでも日本語・高精度DECIMAL・TIMESTAMP(6)・バイナリ・NULLの往復と
重複エラー後のROLLBACKを確認しています。物理ページの充填率や圧縮率の測定、
同時実行時のロック検証、分割表、列単位の一部の高度な属性は引き続き対象外です。

## Native column attributes and SHARE FIX definitions (10-00)

| Optional column specific | Meaning / validation |
| --- | --- |
| `hirdb.DEFAULT_COLUMN=Y` | NOT NULL WITH DEFAULT; conflicts with an explicit `defaultValue` and repeating/XML columns are rejected |
| `hirdb.SYSTEM_GENERATED=Y` | WITH DEFAULT SYSTEM GENERATED; DATE/TIME only, distinct from identity or a computed formula |
| `hirdb.SUPPRESS_INF=Y` | Character SUPPRESS; non-FIX scalar CHAR/MCHAR/NCHAR only; ineffective short lengths are rejected |
| `hirdb.COMPRESS_COLUMN=Y` | COMPRESSED on BINARY (length >=256) or XML |
| `hirdb.COMPRESS_PARTITION_BYTES` | Optional BY size in bytes, 32000..2147483647 for BINARY, 1048576..2147483647 for XML |
| `hirdb.LOB_RDAREA` | Required single RD area for a direct BLOB column |
| `hirdb.RECOVERY_TYPE` | A: ALL, P: PARTIAL, N: NO; direct BLOB columns only |

CREATE TABLE and ALTER ADD COLUMN share these validations and clauses. The
generator does not purge existing data to make ADD succeed: 10-00 rejected the
tested NOT NULL WITH DEFAULT ADD on a populated table. The integration test
explicitly purges only its dedicated table, then verifies ADD on the empty table.
Changing these attributes on existing columns remains unsupported.

The column-set query now reads all selected columns and left-joins SQL_DIV_COLUMN
for direct BLOB placement. It remains one JDBC getColumns call plus one catalog
query, with no per-column SELECTs. K/M/G sizes are normalized to bytes. Multiple
LOB placements are rejected rather than collapsed. JDBC generated flags must
resolve to the native DATE/TIME SYSTEM GENERATED catalog flag; unknown generated
columns still fail. WITH DEFAULT is retained as a native flag rather than a
guessed literal from JDBC. Reserved/update-only and character-set attributes are
retained for inspection and rejected by CREATE when unsupported.

Declared BLOB lengths now generate `BLOB(n)` instead of silently using the
generic maximum-length BLOB definition. Function argument types use separate
type validation and do not require column storage. The BLOB argument function's
catalog read, generic DROP, recreation and execution were verified on 10-00.
These are metadata representation and correctness changes; no shared API or
dependency changed.

Set table specifics `hirdb.FIX_TABLE=F` and `hirdb.SHARED=S` for SHARE FIX TABLE.
Only permanent fixed layouts are accepted; foreign keys involving shared tables
are rejected. CREATE, metadata extraction, DROP and recreation were verified on
the single-server evaluation installation. Shared-table DML/administration and
parallel-server shared RD areas have not been validated.

The new real-server scenarios verify native numeric/string defaults, generated
current date/time overriding supplied values, preserved trailing CHAR spaces,
compressed BINARY byte retrieval, compressed XML insertion/XMLEXISTS, and BLOB
byte-array transfer through sqlapp's type handler. The dedicated BLOB test uses
the existing RLOB1 area with RECOVERY ALL; it does not resize or reconfigure it.
PARTIAL/NO syntax is document-based, not exercised on that existing area.
Compression ratios and LOB streaming/batch behavior are not claimed as verified.

Explicit-transaction tests also confirm that CREATE/DROP TABLE persist after
ROLLBACK on 10-00. This must not be confused with the separately verified DML
rollback behavior.

今回の一括対応では、WITH DEFAULT・DATE/TIMEのSYSTEM GENERATED、文字列SUPPRESS、
BINARY/XML圧縮、BLOBの単一領域配置・RECOVERY指定、単一サーバでのSHARE FIX定義を
実装・検証しました。BLOB長の無視も修正しています。共有表のDML・並列サーバ運用、
範囲分割以外の分割表／分割LOB、更新専用列・予備列などは残っています。

## Range partitions, UDTs and table privileges (10-00)

Single-column numeric range partitioning uses the ordinary `Table.partitioning`
model with `PartitioningType.Range`, one NOT NULL SMALLINT/INT/DECIMAL/NUMERIC key,
and ordered partitions whose `tableSpaceName` identifies an RD area. Finite
`highValue` boundaries must have `highValueInclusive=true`; the final partition
uses `MAXVALUE`. This is a documented exception to the project's half-open
default: HiRDB stores values **up to and including** each finite boundary.
Integer and decimal boundaries are checked for exact representability. Adjacent
RD areas must differ. Logical partition names are not emitted by native SQL;
metadata uses P1, P2, etc. An explicit lower bound is not supported.

Tables with numeric RANGE or numeric composite HASH1 partitions and
explicit B-tree partition placement can be recreated. Partitioned primary keys and BLOBs and numeric multiple-column HASH1 are
supported as detailed below. String-boundary layouts, other hash functions,
temporary/shared partitioning and partition ALTER fail explicitly. Numeric
RANGE/RANGE matrix generation and reading are document-tested only. The table reader fetches all requested partition rows in one
additional SQL_DIV_TABLE query, checks ordinals and the unbounded terminal row,
and never queries per partition. A table set without partitions still uses the
existing seven calls; a partitioned set uses eight.

UDTs use `Type.columns` with native types, declared attribute order and
`hirdb.ENCAPSULATION_LEVEL` (PRIVATE/PUBLIC/PROTECTED). The type specific
`hirdb.CONSTRUCTOR_VISIBILITY` preserves constructor access (default PRIVATE).
`hirdb.NO_SPLIT=Y` retains the native attribute qualifier. Catalog joins read
attributes and constructor visibility in one query and compare against N_ATTR.
The server does not store complete CREATE TYPE text for attribute-only types.
Source-backed member methods are read in a second **set-based** query, with
strict `hirdb.metadataCharset` decoding, visibility and count validation. Their
declarations plus modeled attributes become a complete executable `definition`;
the columns remain supplemental metadata. Missing/invalid member sources fail.
Parent identity is preserved as `hirdb.SOURCE_SCHEMA`/`hirdb.SOURCE_NAME` and
emitted as UNDER. Attributes represent only declarations in that type, excluding
inherited attributes. BLOB(n) attributes are supported. Bulk type CREATE sorts
parents/dependencies before children; DROP reverses this order. Cycles and
duplicate identities fail. Commented UDT generation remains unsupported.

UDT table columns retain a qualified `hirdb.UDT_OWNER`/`hirdb.UDT_NAME` identity
as `DataType.STRUCT`. The existing column-set join resolves the native type;
the generic reader's extra scan of every schema type is bypassed. Large-binary and partitioned LOB UDT column storage is rejected rather than
losing placement. Direct BLOB attributes use column specifics
`hirdb.LOB_ATTRIBUTE.<attributeName>=<RD area>` and optional
`hirdb.RECOVERY_TYPE=A/P/N`. The column-set join reads SQL_DIV_COLUMN and
validates allocation count without extra queries. Nested paths are now supported when catalog depth/leaf names identify a unique
path through the batched type graph; ambiguous paths fail explicitly. Native constructor SQL is used for data tests;
automatic UDT literal conversion and JDBC value transfer are not implemented.
NOT NULL, arrays, lengths and scales on abstract columns are rejected.

The table privilege entry point composes the shared model with safe native options:

```java
var right = ((HiRDB) dialect).createTablePrivilege("APP", "T", "PUBLIC", "SELECT");
var grant = dialect.createSqlFactoryRegistry().createSql(right, SqlType.GRANT);
var revoke = dialect.createSqlFactoryRegistry().createSql(right, SqlType.REVOKE);
```

SELECT, INSERT, UPDATE, DELETE and ALL are supported. The standard catalog
ObjectPrivilegeReader reads explicit grants in one SQL_TABLE_PRIVILEGES query;
implicit owner rights (G flags/owner rows) are not replayed. Native HiRDB has no
GRANT OPTION or hierarchy clause here, so those options, specific names and deny
states fail instead of being dropped. The convenience entry point disables the
shared model's default hierarchy flag; manually built ObjectPrivilege models
must do the same. Execution still requires the appropriate connected owner.
User creation/removal and DBA/SCHEMA/CONNECT rights are described below.
RD-area grants are now supported as described below; role administration is outside this implementation.

Real tests recreate a range table in the existing RDDATA10/SIUSER11 areas and
verify 99/100/101 around an inclusive boundary. They recreate a UDT with public
and private attributes, a UDT-valued table and a member-function type; the native
constructor yields a non-NULL value and the recreated public function returns 7.
Four PUBLIC privileges are individually granted, read and revoked on a dedicated
table. Existing sample objects and RD-area definitions are not changed.

`createTablePrivilege` is an additive HiRDB-specific API. Exported Schema models
now include partition bounds, Types, STRUCT columns and explicit privileges.
No shared-core API or module dependency changed. Type batches are dependency
ordered, but whole-catalog replay still requires review for unsupported features
and explicit authentication secrets for account creation.

今回の一括対応では、数値1列の範囲分割、属性付きUDT・ソースを取得できるメソッド、
UDT列、表のGRANT／REVOKEを実装・実機確認しました。分割境界はHiRDBの包含上限を
明示して保持します。続く対応で、継承型・直接BLOB属性を持つ型、HASH1分割と通常B-treeの
分割索引、ユーザ作成・削除とDBA／SCHEMA権限も実装・実機確認しました。ネストしたUDTの
LOB配置、複数列HASH1、分割PK・分割LOB、RDエリア権限も追加対応しました。
多次元分割は数値2次元の範囲分割を実装していますが、実機にAdvanced High Availabilityがないため
ドキュメントと模擬カタログでの検証のみです。続く対応で混在RANGE/HASH1と多次元PK／LOB配置も
実装・模擬検証し、分割ネストUDTのLOB配置は実機確認しました。権限委譲などは未対応です。
全機能の実装完了を意味するものではありません。

## Inheritance, LOB attributes, divided indexes and account rights (10-00)

`PartitioningType.Hash` generates NOT NULL numeric-key flexible HASH1
partitioning (multiple keys are now supported as detailed below). Each partition
supplies only `tableSpaceName`, without bounds.
The reader checks native hash function and key count in the existing batched
partition query. RANGE bounds remain inclusive as documented above.

For a divided B-tree `Index`, set `index.partitioning` to a `Partitioning` whose
only contents are ordered `Partition.tableSpaceName` entries. Leave its type,
keys and bounds unset: routing is inherited from the table, not independently
specified by the index. Supply one entry per table partition. The index reader
fetches SQL_DIV_INDEX once for the entire requested set when needed; ordinary
indexes incur no additional query. Divided primary keys now retain ordered native placement in constraint specifics;
cluster/plugin matrix layouts are now modeled below, subject to AHA/capacity verification limits.

The standard catalog `UserReader` reads account names, DBA status and native
SCHEMA privilege flag, never passwords. `UserPrivilegeReader` reads CONNECT,
DBA and explicit SCHEMA grants in one SQL_USERS query. SCHEMA flag S means
schema ownership; it is retained on User, not fabricated as a SCHEMA grant.
Reading SQL_USERS requires native DBA or audit authority.

```java
var account = new User("APPTEST").setPassword(passwordFromCaller);
var create = registry.createSql(account, SqlType.CREATE);
var right = new UserPrivilege().setGranteeName("APPTEST").setPrivilege("DBA");
var grant = registry.createSql(right, SqlType.GRANT);
var revoke = registry.createSql(right, SqlType.REVOKE);
var remove = registry.createSql(account, SqlType.DROP);
```

User CREATE emits native GRANT CONNECT (or GRANT DBA for `admin=true`) with an
explicit password. Native GRANT may also update an existing account/password;
callers must verify the intended account identity before execution. Account
names and passwords use 1..30 ASCII letters/digits beginning with a letter;
underscores are invalid authorization identifiers. Passwords are emitted quoted
to preserve case. Live JDBC authentication was verified using uppercase secrets;
mixed-case driver authentication conventions remain unverified. Do not log
credential-bearing SQL. Reader output has no password and cannot recreate an
account until the caller supplies one. OS authentication, account locking,
expiry, default schema and delegation/deny options are rejected. Bare CONNECT
GRANT through UserPrivilege is rejected because it can remove authentication;
use User CREATE with an explicit password instead. DROP emits REVOKE CONNECT:
first revoke DBA and remove owned schemas explicitly, as required by HiRDB.

Dedicated real tests recreated an inherited type containing BLOB(1024),
recreated its table allocation in existing RLOB1, and preserved binary bytes
through an attribute UPDATE/SELECT. RANGE and HASH1 indexes were read/recreated
with two RD areas and queried around 99/100/101. A dedicated account was created,
authenticated, granted/revoked DBA and SCHEMA, and allowed SELECT only while the
explicit table grant was present. The account, tables, indexes and types were
removed after verification. Existing USER1 rights and sample objects were
preserved; no RD area was created or resized for these tests.

Remaining unsupported scope includes other hash functions, ambiguous nested LOB paths, user
delegation/role administration, and the
operation limitations in the capability table above. This does not claim full HiRDB SQL
coverage.

The current verification command was `gradlew.bat -I .tmp/hirdb-isolated-build.gradle
-I .tmp/hirdb-selected-tests.gradle :sqlapp-core-hirdb:check
:sqlapp-core-hirdb:hirdbIntegrationTest -PhirdbDriverJar=<local driver jar>`.
All 103 offline tests passed. Of 42 selected live tests, 41 passed and one
partitioned XML capacity test skipped. The live
selection excludes only `xmlPluginIndexRecreatesFromMetadata`: its dedicated
XML LOB area was previously removed. Existing SI_IDX metadata remains verified.
Catalog verification found zero remaining dedicated test tables, types, indexes
and accounts, with USER1 DBA=Y/SCHEMA=S and SI_IDX unchanged. No shared module
behavior was changed. User metadata and additional native placement details now
appear in exported catalogs; SQL_USERS access requires appropriate authority.

## Composite partitions, divided PK/BLOB, nested LOB paths and RD areas (10-00)

Numeric HASH1 keys can now contain up to 16 distinct NOT NULL numeric columns.
`hirdb.FIX_HASH=Y` on Table emits FIX HASH; the default remains flexible HASH.
Native 10-00 rejects PRIMARY KEY on flexible HASH, so the factory fails before
emitting that combination. Multiple-column FIX HASH with a divided PK was
recreated and duplicate-key enforcement was verified on the real server.

A divided primary key stores ordered RD areas in UniqueConstraint specifics
`hirdb.RDAREA_PARTITION.1`, `.2`, etc. The backing Index's partitioning is not
used because UniqueConstraint XML does not serialize that layout. Ordinary
index partitioning continues to use the shared Index.partitioning model.
Primary-key partitions are fetched in one additional SQL_DIV_INDEX query for
the requested set, never per key. Partition counts must match the table layout.

A partitioned BLOB column uses `hirdb.LOB_PARTITION.1`, `.2`, etc., with one
distinct LOB RD area per table partition; do not combine this with LOB_RDAREA.
The existing column-set query reads and validates every ordinal and count.
A RANGE table with divided PK and BLOB was recreated in RDDATA10/SIUSER11 and
RLOB1/SQLAPP_HIRDB_LOB2. Rows 99, 100 and 101 preserved their binary bytes and
PK uniqueness after recreation. SILOB11 is occupied by the sample XML plugin;
it was not reused or changed.

Nested UDT LOB placement uses a path such as
`hirdb.LOB_ATTRIBUTE.A..B=RLOB1`. Every component is quoted separately in DDL.
SQL_DIV_COLUMN exposes a leaf name and depth, not a complete path. Therefore,
when nested or inherited storage is present, one additional query reads the
non-system type/attribute graph across schemas. Java resolves reachable paths,
checks declared counts, cycles and missing types, and caches results within
that read. This is a constant-query alternative to per-type recursive SELECTs;
no cross-connection cache is retained. Multiple matching leaf/depth paths fail
rather than choosing an allocation. Partitioned UDT LOB storage is now supported as described below. A real nested constructor/attribute update preserved BLOB bytes.

Two-dimensional numeric RANGE/RANGE matrices use ordinary Table.partitioning:
RANGE primary/subpartitioning types, one key per axis, inclusive finite high
bounds plus terminal MAXVALUE on each axis, parent Partitions for rows and
SubPartitions for cells. Parent RD areas are unset; each cell supplies a distinct
RD area. All rows must have the same second-axis boundaries. CREATE emits
PARTITIONED BY MULTIDIM. The reader batches SQL_DIV_TABLE plus SQL_PARTKEY,
checks complete row-major cells and reconstructs both axes. Mock catalog tests
cover multiple tables, query counts, missing cells and inconsistent bounds.
**This matrix support is not live verified:** the installed trial rejected the
native CREATE with KFPA11948-E because Advanced High Availability is absent.
Numeric RANGE/HASH matrices and matrix PK/LOB placements are now implemented
as described below; standalone matrix indexes remain rejected.

RD-area rights use the canonical ObjectPrivilege model: `privilege=RDAREA`,
`objectName=<RD area>`, no schema, hierarchy, grant option or deny. The common
entry point provides safe native options:

```java
var right = ((HiRDB) dialect).createRdAreaPrivilege("PRIVATEAREA", "APPTEST");
var grant = registry.createSql(right, SqlType.GRANT);
var revoke = registry.createSql(right, SqlType.REVOKE);
```

ObjectPrivilegeReader reads table and RD-area grants in one UNION query.
Schema-filtered reads return table grants only. Distinct areas remain distinct
canonical object identities; an unknown grantor is not invented. Native PUBLIC
RD areas cannot simultaneously have private user grants (KFPA11578-E).
The real rights test grants/reads/revokes only the new private LOB area for a
fresh dedicated account. It does not alter any existing PUBLIC grant.

The administrator created SQLAPP_HIRDB_LOB2 in a dedicated 32MB file system at
`.tmp/hirdb-partition-storage/fs`; its only initial grantee is USER1. The initial
script omitted an 8KB buffer assignment and the first divided-LOB CREATE failed
with KFPA11918-E. After confirming the area was empty, the administrator
recreated only this area with existing 8KB gbuf06; the test then passed. This
assignment is temporary until normal restart. Before a future restart, arrange
a persistent buffer definition or recreate the empty dedicated area; no server
configuration was edited here. The area and file system are intentionally kept
for regression tests, alongside the existing temporary area. Removal scripts
are prepared in `.tmp/hirdb-partition-storage`; remove test objects first and
verify the catalog before deleting its storage file.

To include the two dedicated-area tests, additionally set both
`HIRDB_PARTITION_LOB_RDAREA=SQLAPP_HIRDB_LOB2` and
`HIRDB_PRIVATE_RDAREA=SQLAPP_HIRDB_LOB2`. Without these explicit settings the
new real-DB methods skip, while ordinary test/check remains database-free.
The separate XML plugin index-creation test remains excluded because its old
private XML LOB area was removed. Existing SI_IDX is read only.

Changes stay in sqlapp-core-hirdb with no shared API or dependency change.
`createRdAreaPrivilege` is additive. Exported metadata now includes composite
keys, matrix axes, divided PK/BLOB placement, nested allocation paths and
catalog-level RD-area privileges. Consumers must handle these fuller models;
there is no stable pre-1.0 metadata compatibility guarantee.

Prior batch verification (2026-12-13): module `check`, 98 offline tests and
40 selected real-database tests passed with zero failures/errors/skips using
both dedicated-area environment variables. Matrix operations are not included
as successful real tests; the native AHA requirement was observed separately.
Only the existing XML index-creation method is excluded. Dedicated test tables,
types, indexes and users are removed by their fixtures; SQLAPP_HIRDB_TEMP and
SQLAPP_HIRDB_LOB2 are retained intentionally for further regression runs.

## Mixed matrices and partitioned UDT LOB storage (10-00)

Numeric RANGE/HASH1 matrices use `PartitioningType.Range` plus
`subPartitioningType=Hash`. The first dimension has one key and numeric inclusive
bounds; the second has ordered NOT NULL numeric keys and cells without bounds.
The total key count is limited to 16. Table specifics `hirdb.SUB_HASH_NAME=HASH1`
and `hirdb.SUB_FIX_HASH=Y/N` describe only the second dimension; HASH1/flexible
are the defaults. Root HASH_NAME/FIX_HASH flags are invalid on a matrix. PKs
require FIX HASH when the second dimension is hash; flexible HASH PKs fail
before SQL execution. Other hash functions remain unsupported.

The native reader now joins SQL_PARTKEY to SQL_DIV_TYPE within the existing
matrix-key query. It preserves function, FIX/flexible mode, all secondary keys
in HASH_KEY_NO order and native key counts, and validates missing/inconsistent
rows. SQL_DIV_TABLE still provides the complete row-major cell placement.
Reading multiple matrices uses a constant number of queries, without queries
per dimension, key or cell. RANGE/RANGE behavior is preserved.

Matrix primary keys keep the same flat row-major
`hirdb.RDAREA_PARTITION.<ordinal>` specifics. Direct BLOB columns keep
`hirdb.LOB_PARTITION.<ordinal>`. Their lengths must equal the **total cell count**,
not just the first-axis row count. SQL generation reshapes both lists into the
native two-dimensional `IN ((A11,A12),(A21,A22))` form using Table.partitioning.
This also preserves XML export without adding shared-core model fields.
Standalone matrix indexes and clustered/plugin placement are now implemented
as described in the next section.

A divided UDT column allocates each BLOB attribute with column specifics:

```text
hirdb.LOB_ATTRIBUTE_PARTITION.A..B.1 = RLOB1
hirdb.LOB_ATTRIBUTE_PARTITION.A..B.2 = SQLAPP_HIRDB_LOB2
```

The final numeric suffix is the one-based table partition/cell ordinal; `A..B`
is the native attribute path. Every path needs a complete ordered list of
distinct LOB areas, matching the table's partition/cell count. Do not combine a
path's divided allocation with `hirdb.LOB_ATTRIBUTE.<path>`. Nonpartitioned
allocation continues to use that original form. Components are quoted separately.
For matrices, the same row-major list is reshaped to the table's two-dimensional
LOB allocation syntax. Recovery modes remain A/P/N on the column.

The column reader collects SQL_DIV_COLUMN rows for every attribute and division,
resolves paths with the existing batched type graph when needed, checks each
path's ordinals and complete count, and compares distinct allocated paths with
the type's expected LOB attributes. No extra query is issued per attribute or
partition. Ambiguous leaf/depth resolution still fails explicitly.

**Live verified:** an ordinary RANGE-partitioned nested UDT with A..B was read,
recreated with its two LOB areas, and updated/read at IDs 99/100/101. Exact BLOB
bytes persisted across commit on both sides of the inclusive boundary. Tests
used only RLOB1 and the existing private SQLAPP_HIRDB_LOB2; no further storage
or server configuration was created or changed.

**Document/mock verified only:** mixed matrices and multidimensional PK, BLOB
and UDT-LOB placement. A fresh native mixed-matrix CREATE was rejected with
KFPA11948-E because Advanced High Availability is absent. These features are
not reported as successful real-server tests. Mock tests cover full metadata
read/recreation, composite hash keys, query counts, missing cells/allocations,
flexible-HASH PK rejection, and both RANGE/RANGE and RANGE/FIX HASH SQL shapes.
The complete final regression uses the command and environment settings above;
the old dedicated XML plugin creation test remains excluded.

All changes are in sqlapp-core-hirdb. There are no new dependencies or shared
public API changes. Existing direct/divided BLOB and nonpartitioned UDT options
retain their meanings; exported metadata gains the new optional attribute
placement specifics and subpartition hash flags.

## Standalone index grids and cluster/plugin placement (10-00)

Physical placement is represented by the shared `Index.partitioning` model:
leave partitioning types, routing columns and bounds unset. Linear indexes use
ordered Partitions with tableSpaceName. Matrix indexes use parent Partitions
without an RD area and rectangular SubPartitions containing the cell RD areas.
The owning Table retains logical RANGE/HASH routing. If available, its shape
must match the index grid exactly. Bounds, compression, missing areas, mixed
linear/grid rows and conflicting index-level tableSpaceName are rejected.
Temporary indexes cannot specify physical RD-area layouts.

The standalone B-tree and MASTER.IXXML factories emit native row/cell placement.
Catalog-read indexes can also be generated without attaching a complete Table:
the factory uses a copy plus the retained schema/table identity, preserving the
original model. Options that need full column metadata still require the table.
Cluster keys remain CREATE TABLE elements; standalone CREATE/DROP of a cluster
key is rejected because it is not an ordinary index operation.

SQL_DIV_INDEX is still fetched once for all requested divided indexes. The same
query joins grouped SQL_PARTKEY dimensions and SQL_DIV_TABLE counts; it does
not add SELECTs per index, cell or dimension. Matrix rows are reconstructed
into the physical grid even when IndexReader is used independently of
TableReader. Missing/unequal dimensions, incomplete rows and count mismatches
fail. This preserves recreatability and XML without new shared model fields.
Ordinary index sets keep their existing query count.

Inline CLUSTER KEY / UNIQUE CLUSTER KEY now use the index's same placement grid.
PRIMARY CLUSTER KEY uses the existing ordered
`hirdb.RDAREA_PARTITION.<ordinal>` constraint specifics, reshaped to the table.
Matrix cluster keys require multiple key columns, as specified by HiRDB. Existing
FIX HASH requirements for primary keys remain in effect. Cluster physical
PCTFREE/split options retain their existing behavior. Plugin placement supports
the existing MASTER.IXXML implementation; other plugin types and XML partial
structure indexes are not silently treated as IXXML. Plugin indexes on FIX
Tables are rejected.

**Live verified:** dedicated numeric RANGE tables with nonunique, unique and
primary cluster keys were read/recreated with two RD areas, exercised at
99/100/101, and checked for duplicate-key enforcement. The existing divided
B-tree, nested UDT and BLOB tests continue to pass.

**Document/mock verified only:** matrix standalone B-tree, cluster/primary
cluster and IXXML placement, since AHA is absent. Tests cover standalone metadata
recreation for all three index kinds, two-query batching, missing cells,
shape/option validation and plugin option quoting.

A real two-partition IXXML CREATE was attempted in the empty RLOB1 and private
SQLAPP_HIRDB_LOB2 areas. It failed with KFPA11997-E, plugin error
`Not enough RD area.filename=Index File`; no successful divided XML index or
search is claimed. The area file-system capacity (32MB for LOB2) is distinct
from the allocated RD-area size, and the current areas are too small for this
plugin operation. They were not resized. The failed test table/index was
removed and subsequent ordinary LOB regressions verify the areas remain usable.

To opt into that capacity-dependent integration method, supply two sufficiently
sized dedicated XML-index LOB areas through
`HIRDB_XML_PARTITION_RDAREA_1` / `HIRDB_XML_PARTITION_RDAREA_2`. Test names must
begin SQLAPP_HIRDB_; the method skips when these explicit targets are absent.
The original single-index test still needs its separate dedicated area and
remains excluded from the selected run. Existing sample SI_IDX is untouched.

The batch also repaired an already committed, syntactically corrupted
HiRDBColumnReader from the last successfully verified generated source, retaining
all partitioned UDT-LOB behavior. The full module and live regressions cover the
repair. No generated sources were edited and no shared-core API or dependency
was changed. Exported index metadata now preserves optional physical grids;
public factory entry points are unchanged.

Latest standalone-index batch verification: `:sqlapp-core-hirdb:check` passed;
103 offline tests passed, and 42 selected real tests completed with 41 passed,
one capacity-dependent divided-XML method skipped, zero failures/errors. The
original single-XML creation method remains excluded from the selection.
Post-run catalog verification found no dedicated test tables, types, indexes or
users and no LOB2 column allocation; LOB2 retains only its initial USER1 grant.
Existing USER1 DBA/SCHEMA status and sample SI_IDX remain unchanged. The existing
TEMP/LOB2 areas are intentionally retained; this batch created no storage areas.

## Native ALTER and bounded JDBC array/XML transfer (10-00)

The diff-based ALTER factory now supports `hirdb.ENQ_RESOURCE_SIZE=P/R` through
CHANGE LOCK PAGE/ROW, direct BLOB `hirdb.RECOVERY_TYPE=A/P/N` through CHANGE
RECOVERY ALL/PARTIAL/NO, and enabling `hirdb.DEFAULT_COLUMN=Y` through CHANGE
WITH DEFAULT. Native default enabling requires an eligible NOT NULL column,
no DEFAULT expression and no removal of an existing native default. Unsupported
specific changes, including LOB relocation and default removal, fail before SQL;
preflight validation also catches removals the shared diff treats as omissions.
End any metadata/DML transaction before executing DDL on HiRDB.

The dictionary stores NULL for row-level locking on permanent base tables. The
reader now represents that documented value explicitly as R; temporary-table
NULL remains unset. This changes exported metadata, not the server's locking.
A real test preserved an existing row, enabled the native zero default on new
rows, changed BLOB recovery, read every attribute back, and changed ROW back to
PAGE. Other partition-maintenance, nullability/type and cluster-key-column ALTER
operations remain outside this batch.

Repeating-column JDBC transfer is now supported through column-aware type
handlers for INT, SMALLINT, DECIMAL/NUMERIC and CHAR/VARCHAR (including modeled
MCHAR/MVARCHAR). Supply Column metadata with inclusive array bounds 1..N.
The handler applies the shared element converters, constructs typed Java arrays,
and calls setObject with the **element JDBC type**, not Types.ARRAY. Collections
and primitive arrays are accepted within the modeled bound; nested/oversize
arrays fail before binding. Empty arrays and NULL both map to the native
zero-element NULL value. NULL elements inside a nonempty array remain NULL.
Reads materialize ResultSet.getArray().getArray() while the result set is open.
The trial implements getArray but rejects Array.free() and createArrayOf(); the
adapter therefore does not invoke those unsupported methods. Other array element
types remain unverified; there is no arbitrary UDT-array transfer support.

Real batch tests covered integer, VARCHAR and DECIMAL arrays, Japanese text,
apostrophes, internal NULL elements, empty/NULL arrays, commit and rollback.
Scalar calls still delegate to their original type handlers. Use the column-aware
JdbcTypeHandler overloads; raw Java-class-only binding does not supply array bounds.

XML JDBC transfer uses the existing typed read/write-expression hooks with
bounded native VARCHAR transport, avoiding raw XML JDBC parameters:

```java
var configured = ((HiRDB) dialect).withOptions(Map.of(
    HiRDB.XML_JDBC_CHARSET_OPTION, "Shift_JIS",
    HiRDB.XML_JDBC_LIMIT_OPTION, "32000"));
```

`hirdb.xmlJdbcCharset` must identify the actual server XML character encoding for
writes; no encoding is guessed. `hirdb.xmlJdbcMaxBytes` defaults to 32000 and
accepts 1..32000. The charset must be ASCII compatible. These options configure
a new dialect, preserving the shared default and metadataCharset settings.
Read expressions use XMLSERIALIZE AS VARCHAR INCLUDING XMLDECLARATION; writes
use XMLPARSE(DOCUMENT CAST(parameter AS VARCHAR)). Values are Java XML strings.
The handler adjusts/adds the XML declaration to the configured transport charset,
checks encoding without replacement and checks encoded length including that
declaration. Oversize or unrepresentable writes fail; oversize reads fail at
XMLSERIALIZE. There is no silent truncation or claim of unrestricted LOB streaming.
XML serialization preserves XML content, not original lexical formatting.

A live test transferred Japanese XML and NULL in a batch, read serialized text
through the handler and checked rollback. Raw binary CAST transport was rejected
by 10-00; requesting a 2GB BINARY projection also caused the old driver to try an
invalid array allocation in an isolated probe. The implemented path uses only
bounded VARCHAR and does not claim large/unbounded XML transfer.

Function DROP retains strict signature validation. The trial rejected
CREATE FUNCTION with INT ARRAY[3] as a parameter (KFPA11105-E), and the SQL
reference's DROP signature does not provide an ARRAY qualifier. No array flag
is silently removed to target a scalar overload. Array-argument function DROP
remains unsupported on this verified version; it is not reported as an omitted
feature that can simply be emitted with generic ARRAY syntax. Existing scalar,
BLOB, UDT and charset-qualified modeled signature generation is preserved.

Direct interval JDBC binding and native bulk loading remain unverified or
unsupported. This batch changes only sqlapp-core-hirdb, adds optional XML
configuration constants/handlers and fuller lock metadata, and adds no shared
API or module dependencies. Older default dialect settings and literal XML
inserts remain available; XML parameter writes now require the actual charset.

### 2026-12-18 verification before large-transfer/partition continuation

The isolated Gradle module `check` passed 108 offline tests. The selected live
suite completed 45 tests: 44 passed and one divided XML-plugin capacity test
was skipped. The legacy standalone XML-storage test was excluded because its
dedicated RD area had already been removed. The live server was local HiRDB
10-00 with its native Type4 driver. Final catalog checks found no dedicated
test tables, types or users; the existing SI_IDX and private RD-area grant
were preserved. Existing dedicated temporary/LOB RD areas are retained.

今回、LOCK ROW/PAGE、BLOB RECOVERY、WITH DEFAULTのALTERと、配列・容量制限付きXMLのJDBC転送を追加しました。
オフライン108件、実機44件が成功し、領域容量に依存する分割XML索引1件はスキップしました。
XML書込みには実際のサーバ文字コードの設定が必要で、最大32000バイトです。
配列引数付き関数は10-00実機でCREATE自体が拒否されたため、対応済みには含めません。
共通モジュールのAPI変更はありません。HiRDB固有の設定と、常設表のROWロック情報の明示化が追加されています。

## Large XML, interval JDBC and partition maintenance continuation (10-00)

This section supersedes the earlier 32000-byte XML and unsupported interval
JDBC limits. Changes are confined to sqlapp-core-hirdb; no shared API,
dependency or server configuration changes are required.

### XML transfer beyond 32KB

`hirdb.xmlJdbcMaxBytes` now accepts **1..5,000,000 bytes**, including the XML
declaration; the default remains 32000. Limits above 32000 use
`XMLPARSE(DOCUMENT ? AS BINARY(n) PRESERVE WHITESPACE)` for writes and
`XMLSERIALIZE(column AS BINARY(n) INCLUDING XMLDECLARATION)` for reads.
Set `hirdb.xmlJdbcCharset` to the actual server encoding for both directions
in BINARY mode. VARCHAR mode still needs it for writes. For example:

```java
var configured = ((HiRDB) dialect).withOptions(Map.of(
    HiRDB.XML_JDBC_CHARSET_OPTION, "Shift_JIS",
    HiRDB.XML_JDBC_LIMIT_OPTION, "1000000"));
```

The handler encodes Java XML strings without replacement and binds bytes.
Reads consume the binary stream with an explicit limit and strict decoding.
Values are materialized in memory, including batch parameters; this is bounded
large-document transfer, not unrestricted streaming. Oversize reads/writes and
malformed or unmappable text fail explicitly. The 5,000,000-byte library cap
stays within the reference's 5MB XMLPARSE document limit; that maximum was not
live-tested. A large Japanese document, NULL batch, commit and rollback were
verified with a 1MiB projection.

Live testing found that XMLPARSE defaults to STRIP WHITESPACE, trimming text
nodes and collapsing whitespace. JDBC expressions and XML literals now emit
PRESERVE WHITESPACE. This intentionally changes generated SQL and preserves
spaces that earlier inserts could lose. Native XML processing still normalizes
line endings and does not preserve DTD, comments, processing instructions or
original lexical formatting. It is not a byte-for-byte archival format.

### Interval JDBC

Use the column type handler's typed SQL expressions: read YEAR TO DAY as
`CAST(column AS DECIMAL(8,0))`, and HOUR TO SECOND as DECIMAL(6,0). Write with
`CAST(CAST(? AS DECIMAL(8,0)) AS INTERVAL YEAR TO DAY)` or the analogous
HOUR TO SECOND expression. The inner CAST makes the protocol parameter DECIMAL;
the outer CAST reconstructs the native interval on the server. Direct interval
parameters/projections remain rejected by the 10-00 driver.

The existing exact packed-decimal codec and canonical interval values are
retained. Real batch tests cover positive/negative values, 9999 years/11 months/
99 days, 99:59:59, zero, NULL, commit and rollback. Fractional seconds, mixed
signs that native intervals cannot represent, and overflow remain errors.
Canonical negative text signs each component, for example
`P-9999Y-11M-99D` and `PT-99H-59M-59S`.
The shared SQL factory consumes these hooks: use `Options.jdbcRead=true` for
typed SELECT projections and column-aware JdbcTypeHandler calls for values.
Raw `SELECT intervalColumn` still exposes an unsupported driver type.

### Partition changes

Ordinary diff-based ALTER now appends RD areas to **dynamic one-dimensional
HASH** tables with unchanged routing keys and existing RD-area order. Each
additional target partition emits ADD RDAREA. Existing and new rows and the
three-area metadata layout were live verified. FIX/FIX HASH, removal/reordering,
and tables with indexes, constraints or LOB/UDT allocation remain rejected;
these require coordinated storage and possibly native rebalance operations.

For destructive numeric RANGE maintenance, use the explicit high-level API:

```java
var plan = ((HiRDB) dialect).planRangePartitionChange(originalTable, targetTable);
plan.sql();                         // one CHANGE RDAREA statement; not executed
plan.purgedRdAreas();               // table rows deleted by native ALTER
plan.destinationRdAreas();
plan.requiresDataReload();          // true
plan.requiresAdvancedHighAvailability(); // true
```

Both arguments are canonical Schema Table models. The planner accepts a single
contiguous 1-to-2..16 split or 2..16-to-1 merge on one numeric RANGE key, preserves
inclusive boundaries/MAX and unchanged outside partitions, and requires distinct
RD areas. Other table differences, indexes/constraints, LOB/UDT columns, matrix
layouts, routing changes and ambiguous purge scopes fail before producing SQL.
No WITHOUT PURGE or program invalidation is inferred. Ordinary ALTER continues
to reject RANGE changes, so a migration cannot silently execute a data-deleting
maintenance statement. Unload affected data before execution, reload it after
execution, and check external references, dependent programs and replica state.
The plan does not perform or guarantee that operational procedure.

**Document-based only:** SQL generation, split/merge/MAX boundaries and rejection
cases were unit-tested against SQL reference CHANGE RDAREA examples (pages
683-692 and 706-707). An empty dedicated live-table attempt returned
KFPA11948-E because Advanced High Availability is not installed; the integration
test records this as a skip. RANGE execution and its deletion/reload behavior
are therefore not claimed verified on this trial.

Sources: [HiRDB Version 10 SQL reference](https://itpfdoc.hitachi.co.jp/manuals/3020/3020656190/B0656190.PDF)
(XMLPARSE/XMLSERIALIZE, CAST, ALTER TABLE ADD RDAREA/CHANGE RDAREA), and the
[earlier Version 10 XMLPARSE rules](https://itpfdoc.hitachi.co.jp/manuals/3020/3020656140/B0656140.PDF)
(document size and whitespace behavior).

今回、大容量XML、期間型JDBC、動的HASH分割への領域追加を実機検証しました。
XMLは設定により最大5,000,000バイトまで受け付けますが、メモリ上に保持する方式です。
RANGE分割・統合は、削除対象領域と必要な製品オプションを明示する計画APIを追加しました。
体験版にはAdvanced High Availabilityがないため、RANGEの実行は未検証です。
XMLPARSEの既定の空白削除を避けるため、生成SQLにPRESERVE WHITESPACEを追加しています。

Remaining limitations include native bulk utilities, unrestricted/archival XML
transfer, matrix and indexed/LOB partition maintenance, FIX HASH rebalance,
nullability/general type ALTER, and other server/driver revision coverage.

### Final regression and cleanup (2026-12-18)

Executed Java 25 / Gradle Wrapper commands with isolated output directories:

```powershell
.\gradlew.bat -I .tmp/hirdb-isolated-build.gradle :sqlapp-core-hirdb:test --tests '*HiRDBLargeTransferPartitionTest' --console=plain
.\gradlew.bat -I .tmp/hirdb-isolated-build.gradle -I .tmp/hirdb-selected-tests.gradle :sqlapp-core-hirdb:check :sqlapp-core-hirdb:hirdbIntegrationTest '-PhirdbDriverJar=<installed pdjdbc4.jar>' --console=plain
```

The module check passed **115 offline tests**. The selected live suite completed
49 tests: **47 passed, 2 skipped** (Advanced High Availability unavailable for
RANGE maintenance; insufficient dedicated capacity for divided XML indexes).
The previous standalone XML-storage test remains excluded because its dedicated
RD area was removed earlier. Initial probes/tests exposed unsupported parameter
forms, default whitespace stripping and test-fixture issues; the final rerun
passed after corrections. This is selected 10-00 coverage, not all versions.

Final catalog checks found zero dedicated test tables, indexes, types and users;
existing SI_IDX and the USER1-only SQLAPP_HIRDB_LOB2 grant were unchanged.
The dedicated temporary/LOB RD areas remain available for subsequent tests.
No server options, buffer configuration, sample objects or credentials were
changed. API additions are HiRDB.planRangePartitionChange and its immutable plan;
XML limit validation now permits values above the previous 32000-byte cap.
XML generated SQL intentionally changes to preserve whitespace.

最終回帰はオフライン115件、実機47件が成功しました。実機2件は前提条件不足でスキップし、
削除済みの旧XML専用領域を使う1件は除外しています。専用テストオブジェクトは後片付け済みです。

## Coordinated matrix/index/LOB maintenance and explicit native DAT loading (2026-12-19)

This continuation is confined to sqlapp-core-hirdb, with no shared-module API
or dependency changes. It supersedes the earlier rejection of all indexed/LOB
RANGE maintenance and matrix maintenance. Execution remains separate from
ordinary diff-based ALTER and is never automatically selected by migration.

### Coordinated partition plans

`HiRDB.planRangePartitionChange(original, target)` now accepts a split or merge
of either numeric RANGE axis of a two-dimensional RANGE/RANGE matrix, or the
RANGE axis of a RANGE/HASH matrix. One-dimensional numeric RANGE still works.
Only one axis changes per statement; one interval splits into 2..16, or 2..16
contiguous intervals merge into one. HASH-axis changes and routing-key changes
are rejected. The plan preserves inclusive bounds and MAX; outside table and
dependent storage must retain their exact placement.

Plans now coordinate every modeled ordinary B-tree index, primary key, cluster
key (including PRIMARY CLUSTER KEY) and direct BLOB column. Supply complete
ordered/grid index placement and the existing RDAREA_PARTITION/LOB_PARTITION
specifics for keys/BLOBs. All layouts must match table dimensions and use
unambiguous distinct RD areas. Multiple BLOB columns share one native FOR COLUMN
clause. Index/key definitions, column types/options and unrelated table changes
must remain unchanged. Plugin indexes, non-primary constraints, abstract-data-type
columns (including UDTs without LOBs), and incomplete/global placements fail.
The native SQL reference prohibits abstract-data-type columns for CHANGE RDAREA;
UDT LOB maintenance is consequently not advertised as a missing generic clause.

`purgedRdAreas()` and `destinationRdAreas()` describe table cells. New immutable
`purgedDependentRdAreas()` and `destinationDependentRdAreas()` maps describe
index/key/BLOB areas, keyed by INDEX:name, COLUMN:name, PRIMARY KEY, CLUSTER KEY
or PRIMARY CLUSTER KEY. **Compatibility:** the public plan record's canonical
constructor now takes these two additional maps; callers constructing records
directly must provide them. Prefer the HiRDB planning entry point.

Unit tests cover both matrix axes and reverse merges, mixed RANGE/HASH, all
storage groups, multiple BLOB columns, primary cluster keys, and rejection of
outside-cell moves/missing placements. A real two-area indexed/BLOB table was
created, read back, planned and kept unchanged; its index and LOB source layout
were checked before cleanup. The generated replacement names in that test are
**document-only placeholders and are never executed**. Coordinated CHANGE
RDAREA execution remains unverified: Advanced High Availability is not installed,
and the trial has only two available ordinary test LOB areas. Ordinary ALTER
continues to reject destructive RANGE maintenance. External unload/reload,
reference checks, native product option and dependent-program handling remain
operational preconditions; the planner does not perform them.

### Native pdload entry point

```java
var load = ((HiRDB) dialect).prepareNativeLoad(
    tableWithRows, newPackageDirectory, Charset.forName("Shift_JIS"));
load.input();
load.control();
load.command(installedPdloadExecutable); // argument list; no shell or credentials
// Explicit native installation environment includes PDDIR and PDUSER.
var result = load.execute(installedPdloadExecutable, nativeEnvironment,
                          Duration.ofMinutes(5));
if (!result.completed()) {
    // Inspect exitCode/timedOut/log and reconcile the server before any retry.
}
```

The destination Schema Table supplies column order/types and rows; add created
rows to `table.getRows()`. This is a local, explicit native utility path, not a
JDBC BulkInsertProvider. PDDIR selects the native installation/server; a JDBC URL
or caller JDBC transaction does not select or contain it. Credentials are passed
only through the child environment. Windows execution requires an administrator
token for this installed pdload.exe. There is no automatic elevation or retry.

Preparation writes a new directory containing extended DAT input and control
files in the explicitly supplied actual server encoding. It supports INT,
SMALLINT, DECIMAL/NUMERIC and CHAR/VARCHAR scalar columns, with strict byte
length/precision validation and encoded text without replacement. NULLs are
explicit empty fields; unset values and row options fail. Strings are quoted and
embedded quotes doubled. Empty strings, the native null marker `*`, multiline
or NUL text, arrays, binary/LOB/XML/UDT columns, specialized/temporary tables,
cluster/plugin indexes and non-primary constraints are currently rejected.
A record is capped at 1,000,000 encoded bytes. maxreclen is emitted in KB (minimum
32), not bytes. Directory/files are never overwritten. Partial files from a
failed preparation are not executable plans and must be inspected/removed by the
caller. Packages contain input data and should be protected like other exports.

Execution uses append mode (no -d), per-row index maintenance (-i s), full logging
(-l a), explicit NULL semantics, lengover=err and **dataerr=rollback**. The -e
switch alone can commit rows before an error; it does not provide rollback.
The package is fingerprinted and checked before launch, stdout/stderr go to a
new log, and a second execution is refused once that log exists. Timeouts and
interrupts stop the local process but do not prove the server stopped/rolled
back. Nonzero/warning exits are failed results. A zero exit reports native
completion only; suppliedRows is not an independently verified insertion count.
Always verify destination values/counts. No crash/timeout transaction guarantee
or caller-owned JDBC atomicity is claimed.

Unit tests verify Japanese/quoted/NULL DAT encoding, strict unsupported-value
rejection, KB record lengths, file alteration detection, no credentials in
arguments, process-failure results and duplicate-execution refusal. The
initial integration attempt was blocked at CreateProcess error=740. After explicit
permission, the same test was run in an elevated Java process and **passed** on
2026-12-19: append/Japanese/NULL and duplicate-key rollback are now live verified
for the dedicated test table, as detailed below. Unelevated execution still skips
for that Windows token limitation. Set HIRDB_NATIVE_HOME and HIRDB_NATIVE_WORK_DIR
in an already elevated Java process; never reuse an old one-shot package after
an uncertain outcome. No native-load performance or crash-recovery claim is made.

Sources: [HiRDB Version 10 SQL reference](https://itpfdoc.hitachi.co.jp/manuals/3020/3020656190/B0656190.PDF),
CHANGE RDAREA pages 683-700 and matrix examples 709-710;
[Version 10 Windows command reference](https://itpfdoc.hitachi.co.jp/manuals/3020/3020655980/B0655980.PDF),
pdload append/index/log options, source.maxreclen, extdat and option.dataerr
(pages 628-646, 658-664, 679-681, 701-702 and 713-714).

多次元の片軸分割・統合と、全索引・主キー／クラスタキー・全BLOB列を連動させる計画を追加しました。
実在する索引／LOB付き表の読戻しと計画作成は確認しましたが、CHANGE RDAREAの実行は製品オプション不足で未検証です。
pdload用DAT・制御ファイルの作成と明示実行APIも追加しました。最初はWindows管理者トークン不足で止まりましたが、
2026-12-19に許可を受けた管理者プロセスで実行し、追加転送・値の一致・重複キー時のロールバックを確認しました。
ネイティブロードはJDBCトランザクションとは独立し、自動選択・自動昇格・自動再試行はしません。

Remaining work includes indexed/LOB HASH ADD coordination and FIX HASH
rebalance, plugin-index partition maintenance, generic/native binary/LOB/array
loading and broader Version 10 revision verification.

### Continuation regression and cleanup (2026-12-19)

Executed the focused HiRDBPartitionMaintenanceTest / HiRDBNativeLoadTest /
HiRDBLargeTransferPartitionTest scopes, the existing HiRDBAdvancedTest UDT
regression, and the indexed/BLOB real-reader planning test. The final command was:

```powershell
.\gradlew.bat -I .tmp/hirdb-isolated-build.gradle -I .tmp/hirdb-selected-tests.gradle :sqlapp-core-hirdb:check :sqlapp-core-hirdb:hirdbIntegrationTest '-PhirdbDriverJar=<installed pdjdbc4.jar>' --console=plain
```

Final result: **126 offline tests passed**; the selected 51-test real-database
suite had **48 passes and 3 explicit skips** (Advanced High Availability,
divided-XML capacity and Windows pdload elevation). The old standalone XML-area
test remains excluded because that area's storage was removed earlier. The
initial full run found a UDT definition-factory delegation failure after shared
SQL builder options began to be consumed; HiRDB now forwards its registry and
options to the delegated factory, and the existing UDT regression passed.
Javadoc/packaging/license checks passed with the existing SqlSplitter @param
warning and Lombok/JDK deprecation warnings.

The local target remained HiRDB 10-00 / its native 10-00 Type4 driver on Java 25.
Final catalogs showed zero dedicated SQLAPP test tables, indexes, types, users,
routines, triggers, sequences and SQLAPP_HIRDB_LOB2 column placements. SI_IDX,
USER1 DBA/SCHEMA rights and the USER1-only LOB2 grant were unchanged. Dedicated
RD areas were retained, and module-local driver trace files were removed.
Native DAT/control/log packages in the temporary workspace are retained as
reviewable artifacts; none contains a credential supplied by this API.

最終checkは126件、実機回帰は48件成功・3件スキップです。旧XML専用領域用の1件は引き続き除外しました。
実機検証用オブジェクトの残存はゼロで、既存SI_IDX・USER1権限・専用RDエリアを保持しています。
計画recordのコンストラクタに従属配置の2つのMapを追加する互換性変更があります。共通モジュールの変更はありません。

### Elevated pdload verification (2026-12-19)

With explicit permission, the focused test
`nativePdloadAppendsJapaneseNullsAndRejectsDuplicateBatch` was executed using
Windows RunAs elevation, Java 25 and the installed HiRDB 10-00 pdload utility:

```powershell
.\gradlew.bat --no-daemon -I .tmp/hirdb-isolated-build.gradle :sqlapp-core-hirdb:hirdbIntegrationTest --tests '*nativePdloadAppendsJapaneseNullsAndRejectsDuplicateBatch' '-PhirdbDriverJar=<installed pdjdbc4.jar>' --console=plain
```

**1 test passed, 0 skipped, 0 failures.** This was a focused rerun, not a new full
51-test suite run. It supersedes the earlier native-elevation skip for this
scenario. No source or public API change was needed.

- An existing row remained intact; pdload loaded 3 additional rows and exited 0.
- Japanese text, commas, embedded quotes, apostrophes, leading/trailing spaces,
  positive/negative DECIMAL and NULL character/numeric values matched exactly.
- A second package supplied a new valid key followed by a duplicate primary key.
  pdload exited 8; its error file reported KFPL31008-E (key duplication, line 2)
  and the log reported KFPL15225-E (rollback called). JDBC verified the original
  4 rows remained and the first new key from the rejected load was absent.

The elevated process received its test credential through a user-protected
DPAPI temporary file, which was deleted immediately after reading. Credentials
were absent from command arguments and generated DAT/control files. The single
native error file created under Windows TEMP was copied into the workspace for
review and removed with elevation. DAT/control/native logs and the wrapper
transcript remain in the temporary workspace. Catalog checks confirmed zero
SQLAPP test tables/indexes and unchanged SI_IDX and USER1 DBA/SCHEMA rights.

管理者権限でpdload実機テスト1件が成功し、スキップはありません。既存1行を保持して3行を追加し、
日本語・引用符・前後空白・NULL・DECIMALの一致を確認しました。重複キーロードは終了コード8で、
先行する正常行もロールバックされ、元の4行だけが保持されました。専用表・索引は後片付け済みです。

### HASH expansion, native rebalance and BLOB/array loading (2026-12-19)

This continuation supersedes the earlier remaining-work entries for ordinary
indexed/BLOB HASH expansion, FIX HASH rebalance and native BLOB/scalar arrays.
The affected module is sqlapp-core-hirdb; no shared-module or dependency change
was needed. Public APIs are additive: HiRDB.planHashPartitionChange,
HiRDB.prepareNativeRebalance and HiRDBHashPartitionChangePlan. Existing
prepareNativeLoad now accepts direct BLOB byte arrays and supported scalar arrays.

- Ordinary one-dimensional HASH ADD RDAREA coordinates table, index, primary/
  cluster key and direct BLOB placements in one operation. Existing placement
  prefixes must remain unchanged. ALTER preserves identifier quoting and schema
  decoration options. Unsupported layouts fail before executing SQL.
- Numeric HASH routing supports HASH1, HASHA, HASHB, HASHC and HASHF; HASHC requires
  INTEGER/SMALLINT. Metadata retains the function and FIX HASH setting. Rebalancing
  functions require an explicit change plan followed by native maintenance;
  ordinary ALTER does not silently run pdrbal. Catalog retrieval remains set-based.
- prepareNativeRebalance creates a reviewable, fingerprinted one-shot package.
  Execution uses exclusive pdrbal, full logging, per-row index maintenance and
  commit unit 100000. Installed HiRDB 10-00 rejected commit unit 0. Execution is
  independent of a caller JDBC transaction; timeout/failure can leave an uncertain
  server outcome and must not trigger an automatic retry.
- Native pdload writes fingerprinted BLOB sidecars and VV scalar arrays. Empty
  BLOB and NULL BLOB are distinct. A zero-element array maps to native NULL;
  nonempty arrays retain NULL elements, including trailing NULLs. Nested/BLOB
  arrays, unsupported scalar types and values outside declared bounds are rejected.
  Native loading is local/single-server and does not stream BLOB input. Control
  files place lobmid, error and rebalance reports inside their dedicated packages.

Java 25 / HiRDB 10-00 verification: **130 offline tests passed**. The selected
54-test live suite had **52 passes and 2 skips** (Advanced High Availability
option and divided-XML capacity). The old removed-XML-area test remains excluded.
The full elevated check/integration command above passed; a subsequent quoting
fix passed its focused four-test scope and the final module check again passed.
Existing Javadoc/Lombok warnings remain.

Live tests confirmed coordinated indexed/BLOB HASH expansion without value loss;
FIX HASH HASHF rebalance physically moved **1371 of 4096 rows**, retained every
value and accepted a later INSERT. Native loading verified 70KB BLOB contents,
empty/NULL BLOBs, Japanese arrays and NULL element counts. A duplicate-key batch
exited 8 and rolled back its preceding valid row.

Dedicated test objects and all seven newly prepared HASH/LOB RD areas were
removed; catalog placement counts were zero. Existing SI_IDX, TEMP, LOB2 and
USER1 privileges were retained. The unreferenced 64MB file
.tmp/hirdb-hash-storage/fs remains locked by HiRDB after RD-area removal; its
physical deletion is pending handle release. No server stop/restart was performed.
Reviewable native packages/logs remain in .tmp; the temporary DPAPI credential
handoff file was deleted.

Remaining scope includes plugin-index partition maintenance, multidimensional
HASH expansion/rebalance, UDT-LOB expansion, native XML/general types and streaming
BLOB input, plus broader Version 10 revision coverage. Numeric HASH support does
not establish DATE/TIME HASHD/HASHE support. Crash recovery and transactional
atomicity across DDL/native commands are not claimed.

索引・LOB付きHASH領域追加、FIX HASHの明示リバランス、ネイティブBLOB・配列ロードを追加しました。
オフライン130件、実機52件が成功し、2件は製品オプション・容量制約でスキップしました。
1371行の実移動、4096行の一致、追加INSERT、70KB BLOBと配列、重複キー時のロールバックを確認しました。
専用オブジェクトと新規RDエリア7個は削除済みです。HiRDBが保持している未参照64MBファイルの物理削除は残っています。


### Plugin and nested-UDT HASH expansion (2026-12-19)

The existing high-level `planHashPartitionChange(original, target)` and ordinary
ALTER factory now support **one-dimensional HASH ADD RDAREA** with:

- MASTER.IXXML plugin indexes, using each index's modeled physical partitions;
- UDT BLOB attributes, including nested paths such as `A..B`, using existing
  `hirdb.LOB_ATTRIBUTE_PARTITION.<path>.<ordinal>` column specifics;
- multiple UDT attributes and direct BLOB columns in the same FOR COLUMN clause.

Supply complete original/target table models. Append the table partition and
matching index/LOB placements, preserving the existing ordered prefix. The
planner reuses column and plugin CREATE validation and the shared dependent
placement validator. Logical/type/plugin-option changes, missing placements,
changed attribute sets and moved old placements are rejected. Nested identifiers
are quoted separately. Existing definitions and metadata query counts are
unchanged; no N+1 catalog queries or shared-module changes were added. Public
signatures are unchanged; previously rejected valid HASH append models now work.
Other plugin implementations are not inferred from arbitrary type names.

For example, after appending the new table/index partitions to a cloned model:

```java
target.getColumns().get("V").getSpecifics()
    .put("hirdb.LOB_ATTRIBUTE_PARTITION.A..B.3", "NEW_LOB_AREA");
var plan = dialect.planHashPartitionChange(original, target);
// Review plan.sql() and plan.requiresRebalance() before executing.
```

The SQL grammar supports FOR COLUMN ... ALLOCATE(attribute IN (...)) and FOR
INDEX placements in ADD RDAREA. **CHANGE RDAREA forbids tables with abstract-type
columns and cannot change a matrix HASH axis.** Consequently, XML/plugin RANGE
split/merge, UDT RANGE split/merge and multidimensional HASH-axis expansion are
not enabled by this change. RANGE-axis maintenance with an unchanged HASH axis
continues through the existing RANGE planner and requires the appropriate product
option. There is no automatic export/drop/recreate fallback. These are native
operation boundaries rather than pending syntax-generation work.
Source: [HiRDB Version 10 SQL reference](https://itpfdoc.hitachi.co.jp/manuals/3020/3020656190/B0656190.PDF),
ADD RDAREA pages 667-672 and CHANGE RDAREA pages 683-684. The reference covers later
V10 revisions; execution below was checked separately on installed **10-00**.

Verification used Java 25 and the installed local trial database:

- Focused HiRDBHashNativeExtensionTest: **7 passed**. Initial new assertions
  assumed SQL whitespace formatting; they were corrected to normalize whitespace.
- Module `:sqlapp-core-hirdb:check`: **133 offline tests passed**, including
  mixed direct/UDT LOB clauses, multiple attributes, plugin validation, changed
  prefix refusal and matrix-HASH refusal. Javadoc/package/license checks passed
  with the pre-existing SqlSplitter/Lombok warnings.
- Selected live integration regression: **7 passed, 0 skipped**. New tests read
  actual metadata, append a third HASH partition, preserve existing rows, insert
  another row and read the new nested-UDT/IXXML placement back. The UDT test also
  verifies that the ordinary ALTER factory emits the explicit plan unchanged.
- The earlier capacity-limited divided XML index recreate/search test now passed
  with adequately sized dedicated LOB areas. Nested-UDT recreation, indexed/BLOB
  RANGE planning, divided indexes and composite HASH/PK regressions also passed.

Commands used the repository wrapper, `.tmp/hirdb-isolated-build.gradle`,
`:sqlapp-core-hirdb:test --tests '*HiRDBHashNativeExtensionTest'`, then
`:sqlapp-core-hirdb:check :sqlapp-core-hirdb:hirdbIntegrationTest` with the seven
explicit method filters and `-PhirdbDriverJar=<installed pdjdbc4.jar>`. This was a
selected live regression, not a new execution of every historical live test.
Set HIRDB_EXTENSION_RDAREAS=true only after preparing dedicated
SQLAPP_HIRDB_EXTLOB1..3 (64MB each in a 256MB filesystem). The extra XML regression
uses HIRDB_XML_PARTITION_RDAREA_1/2; existing UDT regression uses
HIRDB_PARTITION_LOB_RDAREA=SQLAPP_HIRDB_LOB2. Without these explicit opt-ins,
storage-dependent tests skip. All tests create and remove only SQLAPP objects.

Remaining implementation scope includes generic plugin types beyond IXXML,
native XML/general-type transfer and streaming BLOB input, plus broader revision
coverage. Unsupported native partition transformations need an explicit data
rebuild workflow rather than an invented ALTER statement. FIX HASH native
rebalancing with the newly supported UDT/plugin combinations was not exercised
in this batch; the new live tests use dynamic HASH1.


Cleanup for this continuation: catalog checks found zero dedicated test tables,
types, indexes or EXTLOB placements. SQLAPP_HIRDB_EXTLOB1..3 were held/closed and
removed successfully, and a second catalog check found zero remaining EXTLOB
areas. Existing SI_IDX/SILOB11, USER1 DBA/SCHEMA rights and TEMP/LOB2 remained.
Identified prior native utility temporary files and module driver traces were
cleaned. The new 256MB filesystem and prior unreferenced 64MB filesystem remain
open in HiRDB and could not be physically deleted (320MB total); no server
stop/restart was performed. Exact paths and cleanup transcripts are retained in
.tmp/hirdb-extension-storage and .tmp/hirdb-hash-storage. Their RD-area definitions
have been removed, so a future storage-dependent rerun must prepare areas again.


### Generic plugins, native XML and plugin rebalance (2026-12-19)

This continuation affects sqlapp-core-hirdb / HiRDB Version 10. Public method
signatures and module dependencies are unchanged.

Generic plugin data columns use DataType.OTHER with hirdb.UDT_OWNER,
hirdb.UDT_NAME and hirdb.PLUGIN_TYPE=Y. Existing LOB attribute placement specifics
remain applicable. Column hirdb.PLUGIN_DESCRIPTION is retained and SQL-escaped.
Generic plugin indexes use IndexType.Other with explicit hirdb.INDEX_TYPE_OWNER
and hirdb.INDEX_TYPE_NAME; MASTER.IXXML continues to read as IndexType.Xml.
Their ordered physical placements also participate in HASH append planning.
The column reader distinguishes registered plugins through a SQL_PLUGINS join
in the existing bulk query; type/LOB graph retrieval includes MASTER when needed.
No per-column/index queries were added. Plugin binaries and registration are
installation prerequisites: the TypeReader does not invent SQL CREATE TYPE DDL
for registered provider implementations. Partial-structure indexes remain gated.
Only XML/IXXML is installed locally; other providers are document/mock verified.

prepareNativeRebalance now rejects SQL-defined UDT columns before creating an
execution package. This tightens a previously permissive preparation path that
could only fail at native execution. HiRDB 10-00 independently returned
KFPL33501-E for a dedicated SQL-defined UDT table. Plugin columns instead use
paired hirdb.REBALANCE_UNLOAD_FUNCTION / hirdb.REBALANCE_RELOAD_FUNCTION signatures,
for example UNSGMLTEXT(SGMLTEXT) and SGMLTEXT(BLOB). Calls are syntax-validated,
deduplicated by qualified type and fingerprinted in the native control file;
conflicting pairs are rejected. Builtin argument names use native lowercase
spellings (INT maps to integer); plugin type identifiers remain qualified.
XML supplies EXTRACTS(XML) / XML(BINARY), using functions present in the installed
provider's registration definition. Generic signatures must be selected from the
provider's own documentation; they are not inferred from attribute names.

prepareNativeLoad supports SQLXML as file-path input using pdload -K f -G xml.
String documents are encoded in the supplied server charset with a matching XML
declaration, sharing the existing JDBC declaration normalization. byte[] values
must already contain XML encoded for that server and are preserved exactly.
Empty input is rejected; NULL is distinct. XML sidecars are fingerprinted with
DAT/control artifacts. XML loads explicitly request whitespace=preserve, because
native defaults normalize text whitespace. XML arrays and streaming input remain
unsupported. B-tree and IXXML indexes are supported on native XML destinations;
IndexType.Other with explicit MASTER.IXXML is recognized as the same provider.
The native parser validates documents; full logging and dataerr=rollback remain
in force. No automatic native transport selection, elevation or retry was added.

References: [V10 Windows command reference](https://itpfdoc.hitachi.co.jp/manuals/3020/3020655980/B0655980.PDF),
pdload XML file input and whitespace, pdrbal ADT restrictions and paired function
control statements; [V10 SQL reference](https://itpfdoc.hitachi.co.jp/manuals/3020/3020656190/B0656190.PDF),
plugin column/index definitions. Later V10 documentation is checked separately
against installed 10-00 behavior; it is not a claim of all-revision compatibility.

Local environment recovery: an initial 4096-row XML/index batch exhausted trial
system-log space and caused shutdown. All six original log filesystems and the
server configuration were preserved and hashes checked. Native pdfbkup/pdfrstr
restored the log contents into new 512MB filesystems; originals remain archived.
With explicit user authorization, pd_log_auto_expand_size changed from
4100,82000 to 4100,524000. Configuration validation passed, the stopped Windows
service was started and restart recovery completed. Server ACTIVE, rollback of
the interrupted batch to zero rows, and subsequent syncpoints were confirmed.
The interrupted dedicated table was removed; SI_IDX and USER1 privileges remained.
XML rebalance tests now commit every 16 rows and use 512 distributed keys.
These are local evaluation-environment changes, not behavior of the dialect API.
Recovery scripts/transcripts, originals and snapshots remain under the dedicated
temporary recovery workspace and HiRDB area directory; do not discard recovery
logs or rerun initializers as a cleanup shortcut.

Final verification on 2026-12-19: **137 offline tests and 10 selected live tests
passed, with zero failures and zero skips**. The command combined
`:sqlapp-core-hirdb:check` and `:sqlapp-core-hirdb:hirdbIntegrationTest` with
explicit filters for the three native scenarios and seven related XML/UDT/HASH
regressions, the installed driver and the existing isolated-build init script.
This is a selected live regression, not a rerun of every historical live scenario.

Native XML loading verified four rows including a Japanese XML document with 8000 repeated text fragments,
NULL, server-encoded byte input and an empty root element. Every character,
including embedded whitespace, matched after reading through XMLSERIALIZE.
Duplicate-key and malformed-XML packages each returned 8, rolled back the valid
preceding row and left the original four rows intact. No retry reused a package.

IXXML FIX HASH HASHF rebalance moved **172 of 512 rows**, with the native report
showing matching moved/inserted totals and exit 0. All 512 XML values and IDs
matched; a subsequent INSERT and indexed XMLEXISTS search found 513 rows, and
metadata retained all three index placements. The post-rebalance INSERT uses
the configured XML JDBC binding, including its matching server encoding.
SQL-defined UDT native refusal independently returned KFPL33501-E, matching the
preparation-time guard. Other providers beyond installed XML/IXXML remain
verified through documentation and mocks; their binaries were not registered.

Final cleanup: dedicated tables, indexes, types and all dependent placements were
zero before RD-area removal. HD1..3 and EXTLOB1..3 were held/closed and removed
successfully; a second catalog check confirmed zero remaining dedicated areas.
A normal shutdown then released handles to the unreferenced 64MB and 256MB test
filesystems, and both files were deleted. The subsequent normal restart returned
ACTIVE; a fresh JDBC check again confirmed zero dedicated objects/placements and
unchanged SI_IDX/SILOB11, USER1 DBA/SCHEMA rights and the existing TEMP/LOB2 areas.
The recovered log capacity remains in effect. Original log files, verified
snapshots and native backups are retained for recovery review; native test
packages/reports and cleanup transcripts remain in the ignored temporary workspace.
Encrypted credential handoff files and module-local driver traces were removed.

XML転送とIXXML付きFIX HASHの実機検証を完了しました。オフライン137件・実機10件が成功し、
512行中172行の移動、全XML内容の一致、追加INSERTと513行の索引検索を確認しました。
専用RDエリア6個と未参照ファイル320MBを削除し、正常再起動後の残存ゼロも確認済みです。

## Fixed transfer and special-index batch

The authoritative remaining-work baseline is [BACKLOG.md](BACKLOG.md). Its IDs
separate unfinished implementation, missing execution environments and documented
product restrictions.

`prepareNativeLoad(table, rows, directory, serverCharset)` accepts a lazy
`Iterable<? extends Map<String, ?>>`. Map keys must exactly match every canonical
Schema column name; explicitly supply nulls. This overload avoids eager Schema
Row conversion and uses the same validators and one-shot native plan as the
existing overload. No shared Schema conversion semantics change.

```java
Iterable<Map<String, ?>> rows = List.of(Map.of(
    "ID", 1,
    "B", Path.of("payload.bin"),
    "DOC", Files.newBufferedReader(Path.of("document.xml"), StandardCharsets.UTF_8)));
var plan = ((HiRDB) dialect).prepareNativeLoad(
    table, rows, Path.of("new-load-package"), Charset.forName("Shift_JIS"));
// Review plan.input()/control(); execute explicitly with local native credentials.
```

BLOB accepts byte[], InputStream, Path or Blob. XML accepts String, Reader, Clob,
byte[], InputStream or Path. Character XML is encoded incrementally and its XML
declaration is normalized to the server charset. Raw XML bytes/paths are preserved
exactly: callers must provide a matching XML encoding declaration (the installed
XML provider rejects an omitted declaration for Shift_JIS). Each consumed input
stream/reader is closed; unopened inputs in unconsumed rows remain caller-owned.
Blob/Clob objects themselves are not freed by sqlapp. Sidecars use 8KB buffers,
byte limits and streaming SHA-256 fingerprints. Rows are consumed one at a time;
DAT records/arrays are capped at 1,000,000 bytes. Preparation writes a reviewable
package rather than piping directly into pdload. A failed preparation leaves an
incomplete package for inspection; discard it and prepare into a new directory.

Native scalar DAT additionally supports DATE, TIME, TIMESTAMP(0/2/4/6), finite
normal SMALLFLT/FLOAT values or zero, NCHAR/NVARCHAR, BINARY/VARBINARY and both
HiRDB interval kinds. Timestamp precision loss is rejected. BINARY uses quoted
raw bytes with doubled quote bytes; empty binary is rejected because DAT would
map it to NULL. Supported scalar types can also be used in one-dimensional
arrays, except BINARY/VARBINARY and LOB/XML arrays. NULL elements are explicit;
empty arrays retain native NULL semantics. Native utility execution remains
independent of the caller JDBC transaction.

Partial-structure XML indexes use IndexType.Xml plus hirdb.PARTIAL_PATH and
hirdb.PARTIAL_TYPE (INTEGER, FLOAT, DECIMAL(p,s), VARCHAR(n)); optional
hirdb.PARTIAL_UNIQUE_TAG=Y requests USING UNIQUE TAG. UNIQUE implies that promise.
These generate KEY FROM ... AS ... and use ordinary user RD areas. They are
distinct from plugin indexes with USING TYPE MASTER.IXXML and LOB RD areas.
Namespace declarations and paths are preserved as escaped SQL string literals;
the server validates native path syntax. The reader fetches partial paths with
one additional SQL_INDEX_XMLINF query for the complete selected object set.

The fixed batch passed 147 offline tests (`:sqlapp-core-hirdb:check`) and eight
selected local trial tests (`:sqlapp-core-hirdb:hirdbIntegrationTest`), including
full-byte BINARY, nine added array kinds, float boundaries, partial XML index
recreation/uniqueness/DESC, BTree NULL exclusion, streaming LOB rollback and the
previous BLOB/array and IXXML/XML transfer regressions. The IXXML regression now
requires HIRDB_XML_INDEX_RDAREA rather than a removed hardcoded test area. A
short-lived 64MB dedicated area supplied the capacity needed for that check.
See BACKLOG.md for exact coverage, document-only limits and cleanup evidence.

## General ALTER, public UDT transfer and administration

The six continuation scopes and their exact limits are tracked in
[BACKLOG.md](BACKLOG.md). Native ALTER now supports setting hirdb.UPDATABLE=U
(UPDATE) or N (UPDATE ONLY FROM NULL). Table creation supports reserved FIX CHAR
columns (hirdb.RESERVED_COLUMN=R), explicit EBCDIK/UTF16 character sets, timed or
permanent INSERT ONLY tables and opt-in FIX WITHOUT ROLLBACK numbering tables.
Auditor metadata is retained; ordinary account factories reject auditor lifecycle
operations. Public views use native CREATE/DROP PUBLIC VIEW and normal access grants.

For a logical type or cluster-column/order change beyond native ALTER, prepare a
reviewable rebuild instead of guessing ALTER TYPE syntax:

```java
var plan = ((HiRDB) dialect).planTableRebuild(original, target,
    "NEW_STAGE", "OLD_BACKUP", Map.of("VALUE", "CAST(VALUE AS VARCHAR(80))"));
// Review prerequisites, staging DDL and copy expression before execution.
// Copy transactionally, verify values, commit, then reconcile each cutover rename.
// The plan retains OLD_BACKUP and never executes or drops it automatically.
```

The common overload omits the expression map when column types are unchanged.
The plan rejects unsupported dependency layouts; its counts supplement mandatory
value verification and dependency checks. HiRDB DDL cutover is not atomic.

Public SQL-defined UDTs can be copied between distinct modeled tables with a
scalar primary key:

```java
var result = ((HiRDB) dialect).copyUdtRows(
    sourceConnection, idleDestinationConnection, sourceTable, targetTable, types);
```

The destination must be a separate idle auto-commit connection. The method owns
one transaction, restores auto-commit, and rolls back all copied rows on failure.
Canonical type models include nested/parent types. It transfers public attributes
through native constructors, preserves null versus all-null objects, and checks
both catalogs for unsafe subtype layouts. Private attributes, unresolved types,
arrays, triggers and nontransactional destinations are rejected. Per-row LOB
values are materialized; copied/count-verified rows are reported without claiming
an independent value fingerprint. This explicit API does not change generic
Struct binding or automatic JDBC migration selection.

INSERT ONLY without a retention period is permanent: committed rows cannot be
deleted, and a populated table cannot be dropped. Tests must roll back such input.
The initial continuation test committed one row in SQLAPP_HIRDB_ATTRIBUTES; that
single test table remains a documented cleanup blocker. See BACKLOG.md for the
incident, exact native error and preserved storage. Later tests use rollback-only
input and do not create more permanent retained rows.


## V01/V02 prerequisite assessment and environment validation

Use the canonical schema to inspect provider registrations without changing the server:

```java
var assessment = ((HiRDB) dialect).assessEnvironment(connection, schema);
assessment.providers();
assessment.registrationsSatisfied(); // Provider registration only
assessment.manualChecks();           // Unverified runtime, encoding and HA prerequisites
```

The entire required provider set uses at most one catalog query. Missing/wrong-kind
registrations remain explicit; provider installation and binary compatibility are
not inferred. External Java/C routine and type-member metadata retains execution
properties alongside complete CREATE source, without loading external code.

Native DAT preparation now checks UTF16 destination byte length while writing
ordinary UTF-8 input for an actual UTF-8 server. Incompatible explicit charsets
fail before package creation. This does not enable UTF16 whole-file DAT input or
claim JDBC/native execution on the current SJIS instance.

[ENVIRONMENT-VALIDATION.md](ENVIRONMENT-VALIDATION.md) gives separate installation,
verification and cleanup procedures for additional providers, Java/C runtimes,
UTF-8/IVS UTF-8, licensed HA RANGE and other V10 revision/platform environments.
The offline fixture tests and installed XML/IXXML registration check do not replace
those runtime acceptance steps. No compatibility with V9/V11 is added.


## Ordinary-feature regression suite

V01/V02 additional environments are deferred. Use the explicit ordinary suite for
routine maintenance on an authorized disposable V10 database:

```powershell
.\gradlew.bat :sqlapp-core-hirdb:check
.\gradlew.bat :sqlapp-core-hirdb:hirdbOrdinaryIntegrationTest -PhirdbDriverJar=<local-driver-jar>
```

Supply HIRDB_JDBC_URL, HIRDB_USER, HIRDB_PASSWORD and HIRDB_SCHEMA through the
approved process environment, with HIRDB_ALLOW_DDL=true,
HIRDB_ALLOW_TEMPORARY_DATA=true, HIRDB_XML_ENCODING set to the actual server
encoding and HIRDB_METADATA_CHARSET set for catalog source decoding where needed.
A temporary-table RD area must already be configured by the administrator. The
suite does not provision storage or call pdload/pdrbal; proprietary drivers are
not added as dependencies. It is excluded from ordinary test/check.

The tagged suite covers representative table ALTER/rebuild, PK/FK/CHECK and indexes,
views, sequences, SQL routines/triggers, temporary lifetimes, scalar/array/interval/
XML JDBC transport, pagination, Unicode/quotes, generated DML and rollback behavior.
It is not the complete environment-dependent integration suite. Its tests create
and remove only dedicated objects; native utilities, V01/V02 installations and
permanent INSERT ONLY data are excluded.

Stabilization fixes include XML charset/limit-aware Dialect equality, a single
normalized XML declaration for BOM-prefixed strings, and strict index/primary-key
column-count/ordinal validation without extra catalog queries. Existing valid
models retain their SQL. Incomplete catalog snapshots now fail explicitly instead
of returning a shortened key. See [STABILITY-REVIEW.md](STABILITY-REVIEW.md) for
coverage, evidence and limits. The earlier retained ATTRIBUTES table/one row is
still an unresolved cleanup incident, separate from this suite's cleanup.
