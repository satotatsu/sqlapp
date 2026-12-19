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
| D01 | Reserved/update-only column attributes and character-set DDL | Planned |
| D02 | General ALTER/rebuild for logical column changes and cluster column/order changes | Planned |
| U01 | User-UDT JDBC value transfer, external member runtime variants and array DROP signatures | Planned |
| A01 | Broader catalog administration, roles and synonyms where native syntax exists | Planned |
| T01 | Additional specialized temporary/table kinds, subject to product support | Planned |
| V01 | Other plugin-provider execution and registration prerequisites | Environment required; only XML/IXXML installed |
| V02 | Other V10 revisions/platforms and Advanced High Availability RANGE execution | Environment required |
| V03 | Broader non-ASCII identifier/source and byte-length interoperability matrix | Planned verification |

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
Eight IDs remain: D01/D02/U01/A01/T01/V03 require further work and V01/V02 require
additional environments. This is a grouped backlog, not a claim of exhaustive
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
