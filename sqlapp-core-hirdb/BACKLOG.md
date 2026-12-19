# HiRDB fixed remaining-work baseline

Baseline: 2026-12-19, HiRDB V10, installed trial 10-00 / Java 25.
This is the authoritative remaining-work list; historical README continuation
sections are evidence, not additional work items. IDs and acceptance scopes stay
fixed. Split an item only with an explicit explanation; do not infer a percentage
of all vendor functionality from these grouped items.

| ID | Acceptance scope | Baseline status |
| --- | --- | --- |
| N01 | Native DATE/TIME/TIMESTAMP input, exact precision and NULL | Implemented; native values/NULL, precision-loss rejection offline |
| N02 | Native REAL/DOUBLE finite values, boundaries and NULL | Implemented; native zero/min-normal/max/both signs, NaN/subnormal/underflow rejection offline |
| N03 | Native national character input, encoded-length checks and NULL | Implemented; native NCHAR/NVARCHAR arrays and NVARCHAR/NULL, charset failures offline |
| N04 | Native BINARY input including all byte values, quoting and NULL semantics | Implemented; native all 256 bytes and NULL; empty rejected explicitly |
| N05 | Native day/time intervals, both signs and bounds | Implemented with shared packed-interval codec bounds; native both signs and NULL |
| N06 | One-dimensional arrays of newly supported scalar types | Implemented; native nine new scalar array types with NULL elements (binary/LOB/abstract arrays rejected) |
| S01 | BLOB InputStream/Path ingestion with bounded memory, length checks and ownership | Implemented; native 512KB stream/Path, 8MB bounded-reader/length/close tests offline |
| S02 | XML Reader/InputStream/Path ingestion with encoding and bounded memory | Implemented; native Reader/Path XML, 8MB bounded Reader and encoding tests offline |
| S03 | Streaming row source that bypasses eager Schema Row value conversion, preserving canonical columns | Implemented; lazy raw-map overload, exact columns and one-pass tests |
| I01 | Partial-structure XML index DDL, bulk metadata and recreation | Implemented; native INTEGER/DECIMAL/VARCHAR, UNIQUE tag, DESC and recreation; namespace escaping/FLOAT documented |
| I02 | Cluster-key NULL exclusion and explicit BTree model acceptance | Implemented explicit BTree with native NULL exclusion/recreation; cluster exclusion is a V10 grammar boundary |
| I03 | General non-NULL excluded-key index values beyond current NULL exclusion | Product boundary: V10 accepts only EXCEPT VALUES(NULL[,NULL]...) |
| D01 | Reserved/update-only column attributes and character-set DDL | Implemented; native reserved columns, UPDATE/UON, EBCDIK and recreation; UTF16 is document-based on this SJIS server |
| D02 | General ALTER/rebuild for logical column changes and cluster column/order changes | Implemented native update attributes and explicit staged rebuild plan; native type/cluster conversion and failed-copy rollback verified; dependency limits remain explicit |
| U01 | User-UDT JDBC value transfer, external member runtime variants and array DROP signatures | Implemented owned-transaction public SQL-UDT copy with nested/null/LOB handling; external runtime deployment is environment-dependent; native ARRAY parameters rejected |
| A01 | Broader catalog administration, roles and synonyms where native syntax exists | Implemented public view lifecycle/grants and auditor metadata/guards; DBA/SCHEMA/access regression verified; roles/synonyms have no V10 native DDL here |
| T01 | Additional specialized temporary/table kinds, subject to product support | Implemented reserved FIX, permanent/timed INSERT ONLY and numbering tables; native tests passed; cleanup blocked for one committed permanent INSERT ONLY row (see incident below) |
| V01 | Other plugin-provider execution and registration prerequisites | **Deferred by maintainer**; Read-only batched prerequisite API and external Java/C/member metadata implemented and document-tested; other provider/runtime execution requires environment|
| V02 | Other V10 revisions/platforms and Advanced High Availability RANGE execution | **Deferred by maintainer**; UTF16 native DAT destination-byte validation and RANGE boundary tests implemented; other revision/platform/UTF-8/HA execution requires environment|
| V03 | Broader non-ASCII identifier/source and byte-length interoperability matrix | Verified Japanese table/view/column names, remarks/source recreation and byte boundaries; non-ASCII JDBC lookup fixed without N+1; wider charset/platform matrix remains V02 |

## Product boundaries already handled

These are explicit product restrictions, not open syntax-generation promises:
SQL-defined UDT pdrbal (10-00 returns KFPL33501-E); CHANGE RDAREA on abstract-type
tables or matrix HASH axes; unsupported standalone CHECK/FK ALTER on installed
10-00; caller JDBC transaction atomicity for native utilities and nontransactional
DDL. Standalone sequence/current-value/dummy-row SELECT behavior remains gated
until a documented native operation is identified, rather than emitting a guess.

## Acceptance and evidence

Implementation items require focused tests, module check, selected local live tests where
available, failure/rollback checks for transfer changes and dedicated-object
cleanup. Document-only items must state the missing environment or native limit.
Record commands, counts and artifacts here at completion. Installed plugin
implementations are prerequisites; do not synthesize CREATE TYPE for provider
binaries or change shared Schema value-conversion semantics for one dialect.

## Fixed product-boundary decisions

I02: V10 CREATE TABLE cluster-key definitions allow index placement, PCTFREE and
UNBALANCED SPLIT, but no EXCEPT VALUES clause. Cluster-key NULL exclusion remains
an explicit rejection. Ordinary indexes now accept an explicit IndexType.BTree
without emitting a generic index-kind token.
I03: CREATE INDEX form 1 defines EXCEPT VALUES only as a tuple of NULL values;
non-NULL exclusion is not a missing implementation.
Source: [HiRDB V10 SQL Reference](https://itpfdoc.hitachi.co.jp/manuals/3020/3020656190/B0656190.PDF),
CREATE TABLE and CREATE INDEX form 1. I01 uses XML CREATE INDEX form 3.

## Batch scope and limitations

The 20 baseline IDs are unchanged. N01-N06, S01-S03 and I01-I02 have implementations
and selected native coverage; I03 is resolved as a documented product restriction.
D01/D02/U01/A01/T01/V03 are addressed by the continuation below, with explicit
verification/implementation boundaries. V01/V02 still require additional environments.
T01 has one outstanding cleanup incident; it is not a clean-completion claim. This is a grouped backlog, not a claim of exhaustive
vendor feature coverage.

Native coverage uses the local trial 10-00, localhost:22200, USER1, dedicated
SQLAPP_HIRDB_* objects, existing RLOB1 and SQLAPP_HIRDB_LOB2. A temporary 64MB STREAM_IXLOB area in a dedicated 128MB filesystem was needed
for IXXML regression because the existing LOB2 area lacked index capacity. It is
removed after verification. No server configuration or shared Schema conversion
change is needed in this batch.
No other V10 revision/platform/provider was executed. Native interval limits
reuse HiRDBIntervalJdbcTypeHandler; ordinary positive/negative native values and
array NULLs were checked here; exhaustive interval/DAT boundary combinations,
FLOAT partial-index execution and namespace-path execution remain document-based.

The fixed statuses deliberately retain those verification limits. Native BLOB
and XML tests compare complete contents and force duplicate-key rollback; offline
LOB tests use 8MB generated inputs with reads capped at 8KB. The streaming API
bounds ingestion memory but still prepares disk files and per-artifact hashes;
it does not add automatic JDBC streaming or remote utility execution.

## Final verification, 2026-12-19

- Java 25, repository Gradle wrapper, isolated build directory under .tmp.
- Focused HiRDBNativeLoadTest / HiRDBPluginNativeTest /
  HiRDBHashNativeExtensionTest: 16 passed before extending the batch.
- Focused HiRDBNativeStreamingTest and HiRDBMetadataTest passed after the changes.
- `:sqlapp-core-hirdb:check`: 147 tests, zero failures/errors/skips. Javadoc has
  the existing missing @param warning in HiRDBSqlSplitter; the check succeeded.
- `:sqlapp-core-hirdb:hirdbIntegrationTest`: 8 selected tests, zero failures,
  errors or skips; native utilities executed with Windows Administrator rights.
  Selected methods: nativeExpandedScalarAndArrayTypesPreserveValues,
  nativeFloatingBoundariesPreserveFiniteValues,
  nativeExpandedArraysPreserveValuesAndNullElements,
  nativeStreamingBlobAndXmlPreserveBytesAndRollback,
  partialXmlIndexesRecreateFromBulkMetadata,
  explicitBtreeWithNullExclusionRecreatesFromMetadata,
  nativeBlobArrayLoadPreservesBytesNullsAndElementCounts and
  nativeXmlLoadPreservesContentNullsAndRollsBackRejectedBatch.
- Initial native runs found SMALLFLT maximum-text rounding and dictionary
  DECIMAL/VARCHAR length-format differences; implementations were corrected.
  The older IXXML test first referenced removed storage, then exceeded existing
  LOB2 capacity; its RD area is now explicitly configured and the final dedicated
  storage run passed. There are no remaining failures in the selected suite.
- Evidence: .tmp/hirdb-stream-native/final-run.log, final-exit-code.txt (0),
  run-storage.ps1, cleanup.log and cleanup-completed.txt. Native package logs and
  rejected-batch records remain in .tmp for inspection. Normal builds do not run
  the external database tests; the rest of the integration suite was not run.
- Public API: additive HiRDB/HiRDBNativeLoad raw-map Iterable overload; no removed
  API, dependency or shared-module change. Source/docs/tests are in
  sqlapp-core-hirdb. Build output was redirected under ignored .tmp; no intentional
  generated file is part of the changes.

Cleanup completed at 14:43:35 local time: STREAM_IXLOB and its 128MB filesystem
were removed after zero-reference catalog checks and normal shutdown. Normal
restart reported both unit/server ACTIVE. Post-restart catalog checks show zero
dedicated tables/indexes/types/RD-area references, original SI_IDX present, USER1
DBA/SCHEMA rights present and the existing TEMP/LOB2 areas retained. Original
system-log recovery backups were retained. Temporary credential envelopes were
consumed and removed. `git diff --check` for sqlapp-core-hirdb passed.

## Six-item continuation, 2026-12-19

Affected product/version: HiRDB V10, local server/JDBC 10-00. Only the HiRDB
module is changed; existing DialectResolver/older-major behavior is preserved.
Public APIs are additive: `planTableRebuild` (default and expression overloads)
and `copyUdtRows`. No dependency changes or shared Schema conversion changes.

D01 uses native dictionary values: UPDATABLE U/N, RESERVED_COLUMN R and
CHARSET_SCHEMA/NAME. Generation puts UPDATE/RESERVED after constraints and
restricts CHARACTER SET to MASTER.EBCDIK / MASTER.UTF16 on CHAR/VARCHAR.
UPDATE ONLY FROM NULL cannot be NOT NULL, FIX, BLOB or large BINARY. Reserved
columns require plain FIX CHAR without explicit column constraints/defaults;
implicit FIX non-nullability is retained in the model, not emitted after FOR RESERVED.

D02 does not invent generic ALTER TYPE syntax. `planTableRebuild` returns staging
DDL generated from the canonical target model, transactional INSERT SELECT,
verification queries, individually reconciled renames and a retained backup.
Changed type/length/charset/scale requires an explicit copy expression. New
nullable/defaulted columns have unambiguous defaults. No operation executes
automatically and no backup is dropped. Mandatory prerequisites include unused
identities, quiesced writers, independent value verification, and absence of
unplanned incoming FKs/views/routines/triggers/grants. Partitioned, UDT/XML/array,
reserved, INSERT ONLY, numbering and standalone-index/dependency rebuilds fail
clearly instead of producing an incomplete replacement. Native ALTER can set
UPDATE attributes; removing one and arbitrary cluster-column ALTER remain product
or dependency boundaries handled with an explicitly reviewed rebuild.

U01 uses native zero-argument constructors and public attribute projections,
including null markers at every nesting level. `copyUdtRows` requires matching
canonical types and a non-null scalar PK; it owns a separate idle auto-commit
destination connection transaction and rolls back an entire duplicate-key batch.
A single set-based subtype query on each connection prevents silent loss of
polymorphic attributes. Private attributes, missing/recursive types, UDT arrays,
triggers and nontransactional destinations are rejected before DML. LOB values
are materialized one row at a time; this is not a new UDT LOB streaming guarantee.
Count verification is reported, not represented as independent value fingerprints.
External Java/C/member source definitions already replay complete CREATE source;
loading provider binaries and executing external methods remain V01 prerequisites.
Native CREATE FUNCTION rejects ARRAY parameters; the DROP guard now states that
product boundary instead of promising an unimplemented array signature.

A01 adds CREATE/DROP PUBLIC VIEW and verifies grants/revokes from a dedicated
ordinary user. AUDIT_PRIVILEGE is retained with one user query; AUDIT rights are
read in the same privilege query. Ordinary CREATE/DROP user operations reject
an auditor instead of silently recreating an ordinary CONNECT account. GRANT
AUDIT is the current auditor password operation, not GRANT AUDIT TO grantee.
Auditor registration, audit-policy changes and global administration were not
performed. V10 SQL's supported access grants are SELECT/INSERT/UPDATE/DELETE;
there is no native CREATE ROLE/SYNONYM grammar to synthesize here.

T01 adds explicit WITHOUT_ROLLBACK=Y for non-SHARE FIX tables with row locking,
and INSERT_ONLY=Y with optional DELETE_PROHIBIT_TERM/TYPE and SYSGEN_COLUMN_NAME.
Retention types I/Y/M/D mean packed day interval / years / months / days and
require a SYSTEM GENERATED DATE history column. Defaults remain transactional.
Native tests cover empty timed-table recreation, permanent-table enforcement
with rollback-only input, and numbering-table updates surviving rollback.
Commit/session temporary-table and inherited LOB-UDT regressions were rerun.
Elapsed retention expiry and UTF16 transfer cannot be verified on this fixture;
these are documented, not claimed as executed. MEMORY_TABLE in a dictionary is
not evidence of an additional CREATE TABLE option; no syntax is invented.

V03 fixes installed getColumns exact-name lookup returning no fields for
multibyte names: one broader JDBC call is filtered against canonical identity.
A query-count test preserves the two-call scalar metadata bound. Native tests
cover Japanese table/view/column names, source recreation, remarks with quotes,
and successful 10-byte versus rejected 12-byte SJIS VARCHAR input.

Sources: [V10 SQL Reference](https://itpfdoc.hitachi.co.jp/manuals/3020/3020656190/B0656190.PDF),
sections CHARACTER SET, CREATE/ALTER TABLE, CREATE/DROP FUNCTION, PUBLIC VIEW and
GRANT; [Windows command reference](https://itpfdoc.hitachi.co.jp/manuals/3020/3020655980/B0655980.PDF),
section 8.13.2 (falsification-prevented table reorganization).

### Outstanding cleanup incident — T01

The first native test committed one synthetic row in
USER1.SQLAPP_HIRDB_ATTRIBUTES, a permanent INSERT ONLY table without an expiry.
This was a test-design mistake: deletion restrictions should have been checked
before committing. HiRDB rejected DELETE and DROP with KFPA19615-E. SQL reference
DROP TABLE rule 5 forbids dropping a populated INSERT ONLY table; its indefinite
retention prevents ordinary row deletion too. It is stored in existing RDINDX10.
Do not initialize/remove RDINDX10 or attempt dictionary/file edits as cleanup.
Existing shared storage and user data must be preserved. No global restore/reset
has been attempted. This one table/row remains an explicit cleanup blocker.

The replacement ATTRIBUTES_TX tests never commit rows; every rejection case is
rolled back and verified empty before DDL cleanup. Other dedicated objects are
cleaned normally. .tmp/hirdb-remaining-native/STATUS.md tracks the retained object
and verification artifacts. The six-item batch must not be described as fully
cleaned up while that object remains.

### Continuation verification and final inventory

- Focused HiRDBRemainingFeaturesTest and HiRDBMetadataTest passed.
- `:sqlapp-core-hirdb:check`: 156 tests, zero failures/errors/skips. Public API
  Javadoc is complete; only the pre-existing HiRDBSqlSplitter @param warning and
  Lombok Unsafe deprecation notices remain. Generated output stays under .tmp.
- Selected `:sqlapp-core-hirdb:hirdbIntegrationTest`: 13 tests, zero failures,
  errors or skips. The nine new remaining* methods cover reserved/update/charset
  attributes, native ALTER, successful/failed rebuild copy, public views/grants,
  Japanese metadata/source/byte boundaries, nested SQL-UDT transfer and duplicate
  rollback, timed/numbering tables, and the native ARRAY-routine boundary.
  Regressions cover dedicated DBA/SCHEMA/table access, temporary lifetimes/indexes
  and inherited LOB-UDT recreation. Other live tests were not run in this batch.
- Tests use localhost:22200 / USER1 only. There were no new RD areas, native
  utility operations, server configuration changes, restarts or dependency changes.
  Initial failures were corrected (native reserved syntax, transaction boundaries
  before DDL, exact multibyte JDBC metadata lookup, separate source/target LOB
  areas, and attribute ordering). The permanent committed row remains a cleanup
  incident, not a passed cleanup assertion.
- Final catalog snapshot: USER1.SQLAPP_HIRDB_ATTRIBUTES in **RDINDX10**, one row,
  INSERT_ONLY=Y, no expiry. This corrects the preliminary location assumption.
  All other SQLAPP_HIRDB_* tables/types/routines/public views and the two dedicated
  account names are absent. Existing SI_IDX and TEMP/LOB2 were retained. The
  database is reachable. `git diff --check` for the module passed.
- Evidence: .tmp/hirdb-remaining-native/{final.log,final-exit.txt,check.log,
  check-exit.txt,catalog-final.log,STATUS.md}. Final/check exit codes are zero.
  No claim is made that the full integration suite or another platform/provider
  was executed. V01/V02 and the T01 cleanup incident remain outstanding.

### T01 cleanup follow-up investigation

Read-only checks reconfirm one committed row and no deletion interval in
USER1.SQLAPP_HIRDB_ATTRIBUTES. RDINDX10 also holds 14 existing indexes for nine
other tables. SQL/message references and Windows command-reference restrictions
provide no supported table-only deletion/retention-change procedure for this state.
ALTER INSERT ONLY cannot be applied to an already protected/nonempty table;
DROP/PURGE and RD-area initialize/remove are inapplicable. No mutation, shutdown,
recovery or storage modification was performed during the follow-up.
Evidence and an unsent vendor-support draft are under
.tmp/hirdb-attributes-cleanup/{REPORT.md,SUPPORT_REQUEST.md,catalog.log,
area-and-row.log,SHA256SUMS.txt}. This remains an unresolved cleanup incident;
vendor confirmation or a separately designed preservation/rebuild plan is needed.


## V01/V02 document-based implementation continuation

The fixed IDs remain unchanged. [ENVIRONMENT-VALIDATION.md](ENVIRONMENT-VALIDATION.md)
contains the installation, prerequisites, assertions, evidence and cleanup procedures
for additional datatype/index providers, external Java/C/member routines, a separate
UTF-8/IVS UTF-8 instance, licensed Advanced High Availability RANGE changes and
other V10 revision/OS/driver combinations. These procedures are not executed results.

Implemented in sqlapp-core-hirdb only:

- Additive HiRDB.assessEnvironment(Connection, Schema) API: immutable results,
  canonical provider requirements, at most one SQL_PLUGINS query, explicit missing
  or wrong-kind registrations and manual runtime/charset/license checks. It does
  not load libraries, install/register providers or execute DDL. A satisfied
  registration set is not an overall readiness guarantee.
- Function/procedure metadata retains external language/class/name, parameter style,
  JAR and dynamic-result metadata; external type-member metadata is batched with
  existing method sources. Complete CREATE source remains authoritative. Query
  counts stay one for routines and two for member-bearing types. Catalog fields
  were inspected on the available 10-00 instance, without assuming another version.
- Native extended DAT keeps the actual server/input charset and validates UTF16
  CHAR/VARCHAR destination lengths in UTF16BE bytes. Unsupported charsets, MCHAR
  aliases and incompatible SJIS/UTF-8 combinations are rejected before creating a
  package. Whole-file UTF16 DAT input remains explicitly unsupported.
- Document-based fixtures cover source replay and metadata, provider discovery
  across 30 modeled tables, partial XML prerequisites, missing/wrong/duplicate/
  malformed registrations, UTF16 supplementary characters and invalid surrogates,
  and 16-way RANGE split/merge with 17-way rejection and destructive-area scope.

Public API impact is additive; no dependency/shared-model changes are required.
Existing routine language/class/specifics are now populated when available.
Native load no longer silently accepts incompatible explicit character-set models;
callers must pass the actual supported server charset and canonical CHAR/VARCHAR.
V01/V02 runtime acceptance remains pending where the required environment is absent.
The earlier permanent INSERT ONLY cleanup incident remains unresolved.


### V01/V02 verification results

- Focused HiRDBEnvironmentAssessmentTest and HiRDBDocumentedEnvironmentTest:
  12 tests passed. An initial test-only constructor error was corrected before
  these results; no failed build is represented as a passing run.
- Java 25 / repository wrapper, :sqlapp-core-hirdb:check: **168 tests**, zero
  failures/errors/skips. :sqlapp-core-hirdb:javadoc also passed; the two new API
  description warnings were corrected. Only the pre-existing SqlSplitter missing
  @param warning and Lombok Unsafe deprecation remain.
- Selected :sqlapp-core-hirdb:hirdbIntegrationTest: **4 tests**, zero failures/
  errors/skips. Read-only assessment observed server/driver 10-00 and registered
  MASTER.XML / MASTER.IXXML providers with D/I kinds. SQL function recreation,
  procedure argument/callable outputs and member-function recreation/execution
  regressions passed using dedicated objects on localhost:22200 / USER1.
- A final read-only catalog check found no additional SQLAPP_HIRDB_* tables,
  routines or types. The pre-existing permanent ATTRIBUTES table/one row remains;
  SI_IDX and TEMP/LOB2 remain present. No provider registration, runtime install,
  RD-area creation/removal, configuration change or restart was performed.
- No additional provider binary, external Java/C runtime, UTF-8/IVS UTF-8 server,
  other OS/revision or licensed HA CHANGE RDAREA was executed. Those acceptance
  steps remain pending in ENVIRONMENT-VALIDATION.md. Full integration and dependent
  modules were not rerun; this batch changes only the HiRDB module.
- Evidence: .tmp/hirdb-v01-v02-{test,check,live,final,javadoc,catalog}.log and
  .tmp/hirdb-v01-v02-results.json. Final check/integration and Javadoc exits are zero.
  Generated outputs are isolated under .tmp/hirdb-verification-build. The module
  diff check uses git -c core.whitespace=cr-at-eol diff --check for this CRLF tree.


## Ordinary-feature stabilization and deferred environments

V01/V02 are explicitly **on hold at the maintainer's request**. Preserve their
implemented document-based coverage and installation runbook; no provider/runtime,
UTF-8 instance, HA license or additional OS/revision is required to run the ordinary
suite. Do not reopen those items as prerequisites for ordinary-feature acceptance.

The permanent USER1.SQLAPP_HIRDB_ATTRIBUTES row in RDINDX10 remains an unresolved
cleanup incident. This batch does not attempt DROP, retention changes, system
recovery or shared storage removal. The recorded vendor inquiry remains unsent.

The ordinary-feature review and fixes are documented in
[STABILITY-REVIEW.md](STABILITY-REVIEW.md). The new opt-in
`:sqlapp-core-hirdb:hirdbOrdinaryIntegrationTest` runs the `hirdb-ordinary` tagged
suite, separately from offline test/check and the full environment-dependent suite.


Ordinary stabilization evidence: three locally reproduced P2 root causes fixed
(XML transport Dialect equality, BOM/declaration normalization and incomplete
index/primary-key metadata). Focused group: 68 passed. Module check: 174 passed.
Ordinary live suite: 34 passed. All final runs have zero failures/errors/skips;
Javadoc also passed. The ordinary task covers generated composite-key DML and
BOM XML through both transport modes as well as the existing representative suite.
No native utility, additional environment, RD-area change or restart was used.
Detailed evidence and review coverage are in STABILITY-REVIEW.md and
.tmp/hirdb-stability/. The known permanent ATTRIBUTES table/one row remains
unresolved; its presence is explicitly excluded from successful test cleanup.
