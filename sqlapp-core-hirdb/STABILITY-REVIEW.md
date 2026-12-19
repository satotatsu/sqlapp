# HiRDB ordinary-feature stability review

Status: reviewed and stabilized within the ordinary-feature scope; V01/V02 deferred.

## Summary

Reviewed the current dirty working tree based on commit
3c699d0242691e0dd0530d950bc7d60d202fc55b, preserving pre-existing changes.
The scope is HiRDB Version 10 ordinary metadata, DDL/DML and JDBC transfer, with
representative success/failure boundaries across all review domains below.
This is not a claim that every vendor feature or every schema combination was tested.

Three P2 root causes were confirmed and fixed in sqlapp-core-hirdb. All three have
**local code/model reproduction**; no pre-fix database failure is claimed. Fixed
XML and metadata paths were subsequently exercised against the authorized Windows
V10 server/driver 10-00 at localhost:22200 / USER1. No P1 or P3 finding was confirmed
in this review. No dependency or shared-core behavior was changed.

## Findings and fixes

### P2: incomplete index/primary-key metadata could expose a shortened key

Paths: metadata/HiRDBIndexReader.java:70,
metadata/HiRDBPrimaryKeyReader.java:71,
metadata/HiRDBIndexColumnSupport.java:29.

Trigger: a catalog result declares COLUMN_COUNT=2 but contains only ordinal 1;
or duplicates/skips ordinals, changes the count between rows, or repeats a column.
Expected: reject an incomplete/ambiguous schema snapshot. Previously both readers
could return the available columns as a complete key; primary-key order flags also
fell back to ascending for unknown values. Such a snapshot could regenerate a
meaningfully different key/index.

Evidence: fake JDBC input with explicit native count/order fields reproduced the
shortened-key behavior. A read-only native catalog probe independently confirmed
one-based INDEX_ORDER and composite COLUMN_COUNT values. This does not claim the
live catalog was corrupt. HiRDBStabilityTest now covers valid composite keys and
all listed failure boundaries for both reader kinds, with one query per set.

Fix: validate the column count, consecutive ordinals, column identity/duplicates
and A/D direction before adding a column; reconcile complete counts before
returning the model. The existing batched SQL and query counts are unchanged.
Existing metadata fixtures now explicitly provide the catalog count and ordinal.

### P2: BOM-prefixed XML received a misplaced or duplicate declaration

Path: HiRDBXmlJdbcTypeHandler.java:92.

Trigger: a Java XML string begins with U+FEFF, with or without an XML declaration.
Expected: one declaration matching the configured byte encoding, followed by the
same document content. Previously declaration matching started before the BOM and
prepended another declaration, leaving the BOM/old declaration inside the document.

Evidence: local normalization and XML parsing tests reproduce the old output.
After the fix, a live dedicated-table test passes BOM input with/without a UTF-16
source declaration through both VARCHAR (32000) and BINARY (64000) JDBC transport
on the actual SJIS server. Parsed Japanese/entity content is compared, and rollback
is verified empty after each transport. The 64000 limit selects the BINARY path;
the test does not claim a 64KB payload or a separately installed UTF16 environment.

Fix: discard only an initial U+FEFF transport marker before normalizing the
encoding declaration. Native character-stream loading already removes this marker;
the JDBC path now follows the same boundary behavior.

### P2: XML transport settings were missing from Dialect equality

Path: HiRDB.java:157 and :166.

Trigger: two HiRDB instances differ only in xmlJdbcCharset or xmlJdbcMaxBytes.
Expected: distinct configured dialects compare unequal and remain distinct in a
set/map. Previously they compared equal despite selecting different encodings or
VARCHAR/BINARY expressions. No production cache misrouting is claimed reproduced.

Evidence: local equality/hash-set tests compare default, UTF-8, SJIS and extended
binary-limit configurations, including canonical UTF8/UTF-8 alias equality.
Fix: include both canonical XML settings in equals/hashCode alongside metadata
charset and constraint-name position. No public signature is removed.

## Coverage ledger A-J

Checked means representative implementation paths and boundaries were reviewed;
it does not certify every combination or another server release.

| Domain | Status | Concrete paths and strongest check | Limits |
| --- | --- | --- | --- |
| A. Versions/flags | Checked | resolver/HiRDBDialectResolver, HiRDB capability methods and sql/HiRDBSqlFactoryRegistry; supported V10/unknown-major resolution, V9/V11/product-name rejection, options and unsupported MERGE | Other revisions/OS remain V02, explicitly deferred |
| B. Type registration | Checked | HiRDB.registerDataType/setDbType, sql/HiRDBSqlSupport; decimal/length/even TIMESTAMP precision, MCHAR aliases, abstract and array restrictions; module tests and native scalar metadata | No new provider codec or unsupported type mapping was invented |
| C. JDBC | Checked | HiRDBArrayJdbcTypeHandler, HiRDBIntervalJdbcTypeHandler, HiRDBXmlJdbcTypeHandler; scalar/array NULLs, packed intervals, bounds/encoding, BOM and bounded streams; real round trips and batch rollback | SQL-defined UDT/LOB advanced transfer is covered offline here; not added to ordinary live tag |
| D. Metadata | Checked | metadata/HiRDBColumnReader, IndexReader, PrimaryKeyReader, ForeignKeyReader, CheckConstraintReader, SequenceReader, ViewReader, RoutineSupport/SourceSupport; exact names, default flags, full source, batched retrieval and partial-key rejection | Native dictionary-corruption/racing-DDL injection was not attempted |
| E. DDL/change | Checked | sql/HiRDBCreateTableFactory, AlterTableFactory, ConstraintSupport, CreateSequenceFactory, CreateViewFactory, DropObjectFactory and TableRebuildPlan; no-op/shrink rejection, rename/change ordering, PK/FK/CHECK/index/view/routine recreation, staged-copy success/failure | Specialized partition layouts and licensed CHANGE RDAREA execution are outside this ordinary batch |
| F. DML/SQL | Checked | util/HiRDBSqlBuilder and inherited INSERT/UPDATE/DELETE/SELECT factories; LIMIT/OFFSET bounds, key-only UPDATE rejection, unsupported MERGE and generated composite-key DML executed via SqlConverter/JdbcHandler | No claim of native MERGE/UPSERT or dummy-row SELECT support |
| G. Bulk/transactions | Checked | HiRDBNativeLoad, NativeLobWriter, NativeProcess, UdtTransfer transaction/cleanup paths; native plan fingerprint/count semantics, bounded streams, explicit failures, JDBC batch duplicate rollback and rebuild conversion rollback | pdload/pdrbal and administrator utilities were not rerun; native results do not imply caller JDBC atomicity |
| H. Version-dependent behavior | Checked within V10 scope | Existing 10-00 catalog fields/source decoding, driver behavior, rejected unsupported grammar and explicit source/charset configuration | External Java/C, UTF-8/IVS, provider binaries, HA and other versions remain deferred V01/V02 |
| I. Shared/derived code | Checked | Followed SimpleSqlFactoryRegistry, AbstractUpdateFactory, AbstractAlterTableFactory, JdbcTypeHandler, Dialect and CharacterLengths; no HiRDB-derived version subclass; shared default UPDATE already rejects empty assignments | Shared modules were inspected but not changed; no wider cross-dialect test claim |
| J. Tests/assertions | Checked | HiRDBStabilityTest plus existing metadata/type/SQL/stream tests; positive reader paths prevent false exception-only positives; explicit ordinary tags; native values, counts, errors and cleanup assertions | Full environment-dependent integration suite was not run |

The second sweep specifically checked generated DML through the actual shared
executor, rather than accepting only nonempty SQL strings or handwritten JDBC SQL.
It also reviewed FK quoted-column parsing, CHECK source decoding, view fragment
ordering, sequence current-value rejection, rebuild backup/dependency prerequisites,
native process nonzero/timeout reporting and destination rollback/close failures.
HiRDB NCHAR's double-byte-only character repertoire is not treated as a generic
Unicode character-length fallback; no cross-database converter policy was changed.

## Repeatable verification

Java: Amazon Corretto OpenJDK 25.0.3. Wrapper: Gradle 9.9.3.
Real database: authorized local Windows HiRDB server and driver 10-00 / USER1.
The repository driver remains user-supplied; no proprietary dependency was added.

Run offline checks independently:

```powershell
.\gradlew.bat :sqlapp-core-hirdb:test --tests '*HiRDBStabilityTest'
.\gradlew.bat :sqlapp-core-hirdb:check :sqlapp-core-hirdb:javadoc
```

The full module check passed **174 tests, zero failures/errors/skips**. The focused
metadata/stability group passed 68 tests. The corrected reproduction suite failed
four test methods before the three root-cause fixes, then passed after them.
Initial test-harness compile/setup errors were corrected and are not counted as
product reproductions. Javadoc passes with only the existing SqlSplitter missing
@param warning; Lombok Unsafe deprecation and the existing shared unchecked-cast
warning may also appear.

The new task reuses the existing integration task's driver/classpath configuration:

```powershell
.\gradlew.bat :sqlapp-core-hirdb:hirdbOrdinaryIntegrationTest -PhirdbDriverJar=<local-driver-jar>
```

It selects `hirdb-ordinary` tags and requires explicit JDBC target/credentials,
HIRDB_ALLOW_DDL=true, HIRDB_ALLOW_TEMPORARY_DATA=true and actual HIRDB_XML_ENCODING.
Provide HIRDB_METADATA_CHARSET for catalog source decoding where required. A
working temporary-table RD area is a prerequisite; no storage is provisioned by
the task. The ordinary suite is excluded from test/check and contains no native
utility execution, V01/V02 installation or permanent INSERT ONLY input.

The latest ordinary suite passed **34 tests, zero failures/errors/skips**,
including generated composite-key DML, BOM XML, Unicode/quotes, typed values,
arrays/intervals, constraints, indexes, SQL routines/triggers, sequences, views,
temporary-table lifetimes and rebuild success/failure. This is a selected,
repeatable ordinary suite, not a claim that the full integration suite passed.

All build outputs used the existing local init script
.tmp/hirdb-isolated-build.gradle and stayed under .tmp/hirdb-verification-build.
Evidence: .tmp/hirdb-stability/{red,focused,final,ordinary-final,index-catalog,
catalog-final}.log, results.json, COVERAGE.md and start-status.txt. No tracked
generated output, dependency version or local setting was intentionally changed.
Diff verification uses git -c core.whitespace=cr-at-eol diff --check for this tree.

## Compatibility, database impact and remaining risks

Only sqlapp-core-hirdb was changed by this stabilization batch: the three fixes,
metadata fixtures/regressions, tagged live suite, its Gradle entry point and module
documentation. Pre-existing unrelated working-tree changes were preserved.
No public Java API signature was removed. Configured dialect equality/hash codes
now distinguish XML transport settings, and incomplete/ambiguous key snapshots
throw instead of returning partial definitions. Valid catalog models keep their
existing SQL. No user code/configuration migration is required for valid inputs.

Dedicated test objects were created/modified/dropped on the authorized instance.
No server configuration, runtime registration, RD-area provisioning/removal or
restart was performed. Final SELECT-only checks confirm no new dedicated tables,
routines or types remain; existing SI_IDX and TEMP/LOB2 are present.

V01/V02 remain **deferred by the maintainer**, with their installation/verification
runbook preserved in ENVIRONMENT-VALIDATION.md. Native utility execution, other
platforms/revisions and advanced provider/HA combinations were not retested.
No dependent/wider module tests were run because no shared module behavior changed.

**Unresolved cleanup incident:** USER1.SQLAPP_HIRDB_ATTRIBUTES still contains the
previously committed single synthetic row, permanent INSERT ONLY with no expiry,
in shared RDINDX10. This review made no deletion/retention/storage/recovery attempt.
Preserve shared storage/tutorial indexes. A vendor-supported procedure or a
separately designed preservation/rebuild plan is still needed; the support draft
remains unsent. This incident is not represented as a successful cleanup.
