# Default value migration: design proposal

Updated: 2026-11-22. This document specifies planned behavior; it does not
describe an implemented feature or a finalized Java/YAML API.

## Goal and defaults

Make migrations between database products practical by automatically choosing
the target dialect's recommended default expression, including approximate
translations, and reporting semantic differences. Exact equivalence is an
optional requirement, not a prerequisite for ordinary migration.

- Continue with warnings and recommended approximate conversions by default.
- Collect all unsupported expressions rather than stopping analysis at the
  first one. Explain the affected columns and available remedies together.
- Allow transfer to proceed when omitted unsupported defaults cannot affect
  that transfer. Check remaining issues before cutover.
- Offer strict mode for users who require exact conversions. Analysis still
  completes; strict mode prevents applying the affected plan.
- Never hide an omitted default or silently treat an unknown expression as a
  known function or literal.

## Existing implementation and affected modules

The existing implementation provides starting points:

- `sqlapp-core`: `Column.defaultValue` stores SQL text; `Catalog` can serialize
  product name and version. `ColumnMigration` delegates conversion to a target
  dialect and has a narrow native TIMESTAMP conversion helper. Its current
  `Result` has string issues, and `requireComplete()` rejects every issue.
- MySQL readers already quote literals and distinguish generated default
  expressions. Parsing must consume the Schema representation produced by
  readers, not reinterpret raw JDBC catalog values.
- `SchemaCompatibilityAnalyzer` currently compares default strings.
- Assessment's `MigrationTargetDdlGenerator` currently emits only target
  defaults explicitly supplied by mappings. Automatic migration must integrate
  deliberately with this path rather than changing its behavior incidentally.
- PostgreSQL's `PostgresUtils` can populate `identity` and `sequence` as well
  as retaining a serial column's `nextval(...)` default. Consume those fields
  together; do not classify an already modeled generator as an unrelated unknown
  default solely because its SQL contains `nextval`.

Shared conversion concepts and orchestration belong in `sqlapp-core`;
product-specific recognition, rendering and capability checks belong in the
corresponding `sqlapp-core-{db}` modules. Configuration files, reports and
transfer/cutover integration belong in `sqlapp-command`. Gradle tasks expose
properties and invoke commands. Optional UI filtering can consume the report
later; it is not a dependency of the first implementation.

No module dependencies are proposed here. Prefer extending the existing column
migration path over introducing a parallel type/default conversion pipeline.

## Schema preservation and conversion flow

Keep the source expression in the existing `Column.defaultValue`. Preserve the
source Schema/XML; create a separate target Schema using existing model cloning
and ownership conventions. Do not add a serialized common expression field or
`${...}` notation. Existing readers may already normalize source SQL; preserving
the source means preserving their Schema representation, not original DDL bytes.

```text
Source Schema/XML + source dialect + target dialect + optional overrides
  -> target column type conversion
  -> preserve or translate defaults
  -> target Schema + structured conversion report
  -> existing SQL factories / transfer planning / cutover checks
```

Resolve the source dialect from available product/version metadata. Allow an
explicit source dialect when metadata is missing. If it cannot be resolved,
report affected defaults as unresolved rather than guessing. Basic operations
not requiring that resolution may continue.

For the same product, prefer retaining the original expression. Check target
version capabilities, renamed references and available dependencies where
possible. Preserve and report unknown dependencies without claiming execution
was verified. An identified incompatible expression follows the conversion or
unsupported-expression path. Product-family compatibility is a dialect decision,
not a product-name or increasing-version shortcut.

## Internal expression model

Use a conversion-local common representation for basic literals and recognized
current-date/time expressions. It is not a new Schema XML contract. Retain raw
SQL for unrecognized expressions and for diagnostics.

Current-time semantics distinguish:

- Evaluation point: transaction start, statement start, actual call time, or
  unknown/product-specific behavior.
- Time basis: session zone, database server OS time, UTC, or unknown; retain
  relevant environment requirements where known.
- Result kind: date, time, datetime, and their applicable timezone variants.
- Fractional precision: explicit precision, known product default, or unknown.

Do not equate SQL type names across products without type conversion. For
example, a source value containing time can lose time when stored in a target
date-only column. Model function translation and target-column coercion as
separate steps, and report both.

Recognize a bounded set of token patterns, including necessary parentheses,
quoting and known casts. Preserve meaningful casts. Do not infer BOOLEAN from
arbitrary strings such as `'Y'`. Distinguish no default, SQL NULL, and a string
literal containing `NULL`. Parsing must not execute source expressions.

## Candidate selection and optional configuration

First filter candidates to expressions legal as defaults for the target column
and target version. Keep product/version restrictions in their dialect modules.
Then select automatically using a common deterministic preference order that
dialects can override:

1. Preserve result kind.
2. Preserve time basis.
3. Preserve evaluation point.
4. Preserve precision, preferring no precision loss.

Prefer an exact match whenever available. The ordering is a default heuristic,
not a proof of equivalence; dialects define stable tie-breaking and recommended
alternatives. Unknown semantics must not be classified as exact.

Reuse `Dialect.getCurrentDateFunction()`, `getCurrentTimestampFunction()` and
related existing definitions as candidate sources where their semantics fit.
Keep their `DbDataType.defaultValueLiteral` consumers consistent with the same
dialect definitions. Do not create an independently maintained duplicate function
table or assume those convenience methods alone describe every temporal semantic.
Preserve existing method behavior while introducing the richer candidate metadata.

Ordinary use requires no per-column approvals. Optional controls include:

- Strict mode rejecting approximate or unresolved conversions at application.
- Difference-specific policy for warning handling and strict-mode exceptions.
- Function mappings, for example treating a particular user function as a
  specified common expression, with its configured meaning recorded.
- Column-specific target SQL replacement or explicit removal.

Precedence is column override, explicit function mapping, then standard dialect
conversion. Policies evaluate the resulting differences; they do not erase them.
Reject ambiguous or conflicting overrides with actionable diagnostics. Distinguish
unspecified, replacement and explicit removal without overloading blank strings.
Reuse assessment's column default override where compatible with these semantics.

## Report and decision records

Report each applicable default as preserved, converted exactly, converted
approximately, or requiring action. Record explicit user removal separately as
an action so it cannot be confused with an unsupported omission or absent default.

Include resolved source/target column identities, original/target expressions,
products and versions, semantic differences, selection reason, applied rule IDs,
dependency checks and transfer impact. First delivery emits these facts in a
structured report without requiring a persistent decision store. In the later
cutover phase, retain configuration and plan fingerprints so saved decisions can
be reproduced and invalidated when their inputs change. Existing artifact
fingerprint requirements continue to apply; this feature adds no first-phase
decision-persistence subsystem.

Keep the following dimensions separate:

| Dimension | Values / meaning |
|---|---|
| Diagnostic severity | INFO, WARNING, UNRESOLVED; evaluation-point and time-basis differences default to WARNING; precision loss is reported |
| Execution decision | Proceed or blocked for the relevant phase, derived from policy and transfer requirements |
| Resolution (later cutover phase) | Open, corrected, or explicitly accepted with actor, timestamp and reason |
| Verification | Unchecked, statically checked, or checked against a specific database, with individual evidence |

Warnings do not block ordinary execution. An unresolved default need not block
unaffected transfer. `requireComplete()` must check for a usable candidate and
blocking issues for its stated purpose; it must not reject warnings automatically.
Existing unclassified issues initially remain unresolved until reviewed.

Static verification records which references resolve in the target Schema and
which remain external or unknown. Database verification records DDL application,
read-back comparison and value/temporal checks separately. Successful DDL alone
does not prove equivalent values; a successful INSERT is evidence only for the
conditions actually tested. In the later cutover phase, reopen saved resolutions
when relevant fingerprints change.

## Serial columns and existing generators

Include a narrow PostgreSQL serial-to-target-identity path in first delivery.
Prefer existing Schema identity/sequence metadata over reconstructing it from
SQL text. Recognize the associated `nextval` as part of that generator and avoid
emitting both an identity and a separate unresolved DEFAULT.

Automatic conversion requires an unambiguous column-owned sequence, no known
shared or external consumers, and target support for the required generator
behavior. Sequence names or a `nextval` pattern alone do not establish ownership.
Use existing metadata where sufficient; if additional ownership information is
needed, obtain it in the PostgreSQL reader in bulk, without per-column queries.
Record any differences in generator options or explicit-value insertion behavior.

Reuse the existing next-value convention: `Sequence.lastValue` and corresponding
identity state represent the next value to issue, not the last value returned.
Carry start, increment and relevant bounds through the existing generator model.
Do not advance the source generator to discover its state. Explicit-value loading
may not advance a target generator: plan restoration/reseeding after transfer
using existing facilities, and report missing state, collisions or unsupported
restoration rather than inventing a next value. Capture/restore timing must account
for source writes; a stale metadata snapshot is not a cutover guarantee.

Where this narrow conversion cannot be established, keep the issue unresolved
but group it by a stable generator reason and supported remedy, with affected
columns listed together. Batch overrides must remain available. General shared
sequence translation is deferred, rather than silently converted to per-column
identities. The same-product preservation path remains preferred.

## Unsupported defaults, transfer and cutover

In ordinary mode, generated migration DDL may omit an unsupported DEFAULT and
include a human-readable comment, while retaining the original expression and
omission in the structured report. Escape source text safely in SQL comments.
Use the existing SQL factories against the target Schema.

Determine transfer impact from the resolved column mapping and actual execution
semantics, including generated/identity columns, transformations, omitted columns,
DEFAULT tokens and per-row omission behavior. Binding SQL NULL is not equivalent
to requesting DEFAULT. A mapping entry alone does not prove a value is supplied
for every row.

- Proven independent of the omitted default: allow transfer and keep a cutover
  issue open.
- Requires that default: block the affected transfer until a value, expression
  or other valid remedy is supplied.
- Cannot determine independence: report the uncertainty and require a concrete
  decision before executing the affected transfer.

Accepting a cutover issue does not make an otherwise invalid transfer executable.
Analysis and unaffected work can continue. Cutover checks open issues and requires
correction or explicit acceptance, keeping the details accessible to callers.
Automated cutover decision persistence is a later phase. First delivery lists
these remaining obligations in the report and does not claim cutover readiness
or require a new acceptance store to perform unaffected transfer.

## DIFF and verification

DIFF does not perform dialect translation. Compare the translated target Schema
with the actual target database for application verification and rerun planning.

For supported expressions, compare their semantics using the same target dialect
and environment assumptions, including meaningful casts and precision. This is
separate from selecting an acceptable approximate translation between products.
For unknown expressions retain conservative string comparison and report uncertain
differences. Do not normalize inside literals or quoted identifiers indiscriminately.
Do not assume an accepted approximation makes two different expressions equal.

## Scope, compatibility and delivery

First delivery covers basic literals and current-date/time functions for Oracle,
SQL Server, PostgreSQL, MySQL/MariaDB and SQLite, with an explicit supported
product/version matrix established by implementation tests, plus the narrow
owned-serial generator path above. Deliver conversion, a structured report and
transfer-impact decisions first. Persistent correction/acceptance records,
decision fingerprints and invalidation, and automated cutover checks form the
next phase; they are not prerequisites for first delivery.

Other expressions remain visible as preserved or unresolved. Later work can add
other dialects, UUID/user/general sequence functions, broader sequence-to-identity
conversion, and reuse for CHECK constraints or computed columns. General semantic
DIFF normalization and UI support are follow-ups; their absence must remain
visible in verification results.

MySQL `ON UPDATE CURRENT_TIMESTAMP` is separate from DEFAULT conversion. First
delivery preserves it where the target supports its semantics; otherwise report
it as requiring action, with a trigger or application change as possible remedies.
Do not generate a trigger automatically or silently discard existing issues.

Schema XML and existing `Column` APIs remain unchanged. New public conversion
entry points and configuration names are not finalized here. Redesigning
`ColumnMigration.Result` is authorized for this unused migration API, but update
all repository callers and document the source compatibility impact. Other public
APIs and configuration formats retain compatibility.

## Required tests

- Core: source immutability, literal distinctions, semantic differences,
  deterministic ranking, overrides, unknown semantics, warning/strict behavior,
  valid candidates and structured reports. Decision fingerprints and resolution
  invalidation are tested with the later cutover phase.
- Dialects: actual reader representations, supported expressions, quoting,
  meaningful casts, legal defaults per column type, version boundaries and
  preserved-expression dependencies. Test local rules in their owning module.
- Commands: explicit values versus omission/DEFAULT/NULL, generated and identity
  columns, row-dependent supply, unsupported omissions, transfer decisions and
  remaining cutover obligations. Exercise existing assessment integration;
  correction/acceptance persistence tests belong to the later phase.
- Generators: modeled serial identity plus `nextval` is handled once; test owned
  versus shared/ambiguous sequences, quoted names, non-unit increments, unknown
  next state, explicit-value transfer and post-load restoration without consuming
  source values. Test unsupported target options and grouped unresolved reports.
- ON UPDATE: preserve supported behavior and report unsupported behavior separately
  from the DEFAULT result.
- Cross-dialect tests: conversion matrices in `sqlapp-core-dialect-test`, checking
  selected SQL, differences and target Schema rather than only SQL syntax.
- Authorized database tests: generate DDL, apply, read back and compare; INSERT
  while omitting the relevant column and check values, timezone and precision.
  Distinguish transaction and statement time with separate statements in one
  transaction; distinguish statement and call time within one statement with
  controlled evaluation delays. Avoid relying on coincidentally equal timestamps.
- SQLite: compare values produced by omitted-column defaults with values written
  by sqlapp's date/time converters under the repository's ISO-8601 storage policy.
  Check UTC/offset handling, separators, fractional precision and read-back, rather
  than assuming a built-in current-timestamp expression uses the required format.

Run changed tests first, then affected modules and direct dependents. Keep real
database tests separate and require explicit authorization for their targets,
credentials and destructive behavior. No external database access is implied
by this design document.

## Implementation status

Updated: 2026-11-27. Core foundation and the SQL Server to PostgreSQL path.

Implemented:

- `com.sqlapp.data.db.dialect.defaultvalue`: conversion-local expression model
  (`DefaultExpression`, `TemporalSemantics`), a bounded tokenizer, the
  `DefaultExpressionSupport` dialect extension point with
  `StandardDefaultExpressionSupport`, and `DefaultValueMigration`
  (same-product preservation, literal and current date/time translation,
  candidate ranking by time basis, evaluation point and precision, column
  coercion reporting, strict mode, column overrides).
- `ColumnMigration.Result` carries `MigrationDiagnostic` (INFO, WARNING,
  UNRESOLVED) and the default result. `requireComplete()` blocks only on
  UNRESOLVED findings or a missing candidate. String issues from existing rules
  remain UNRESOLVED. New `ColumnMigration.convert(source, sourceDialect, target)`
  converts the type with the target's rule when one exists, then the default;
  the existing two-argument `convert` is unchanged.
- `Dialect.getDefaultExpressionSupport()`, implemented for SQL Server
  (`SqlServerDefaultExpressionSupport`) and PostgreSQL
  (`PostgresDefaultExpressionSupport`), using the forms their readers return.
  PostgreSQL serial `nextval` defaults are recognized as generator defaults and
  reported as requiring action until generator conversion exists.

Verified: unit tests in core, SQL Server and PostgreSQL modules, and
`SqlServerToPostgresDefaultMigrationTest` (dockerTest): defaults read from SQL
Server 2022 are converted, the table is created on PostgreSQL 17, inserted
values are checked, statement-start evaluation is checked within one
transaction, and the stored PostgreSQL defaults are recognized again.

Reuse beyond defaults: tokens keep their source positions and comments are
skipped, `DefaultExpressionTokens.replace` rewrites only recognized ranges,
`DefaultExpressionSupport.recognize` accepts a token range with no column, and
`TemporalTranslator` selects a target expression by expected kind (or the
source kind) without a column. These are the extension points for CHECK
constraints, computed columns and, together with AI-assisted logic migration,
routine and trigger bodies. Finding calls inside longer expressions and
mappings for non-temporal functions with argument rewriting are not
implemented.

Transfer integration (2026-11-28): `TransferSchemaPreparation` converts the
defaults of tables it creates or changes, using the source dialect resolved
from the Schema product metadata, before generating target SQL. The source
Schema keeps its expressions. `Plan.defaults()` holds a
`TransferDefaultConversion` per column (outcome, expressions, differences,
verification, transfer impact, diagnostics); warnings carry the same findings
prefixed `[SCHEMA_DEFAULT_CONVERTED]` or `[SCHEMA_DEFAULT_UNRESOLVED]`, and
`TransferSchemaChangeChecks.openDefaultCount` counts open ones. Bulk copies map
every column one to one and bind every value, so transfer impact is
INDEPENDENT for copied tables and NOT_APPLICABLE for schema-only preparation;
open defaults are omitted from the target SQL and remain cutover obligations.
APPLY_DIFFERENCES keeps an existing target DEFAULT whose recognized meaning
equals the planned one, so normalized spellings are not reported as changes.
A PostgreSQL serial `nextval` default whose column stays an identity is
reported as GENERATOR (handled by the identity); next-value restoration uses
the existing generated-key checks.

Transfer job settings (2026-11-28): the optional `defaultConversion` section of
the transfer job YAML (`TransferJobConfiguration.DefaultConversion`) sets an
explicit source product and major version (taking precedence over Schema
metadata), `strict`, and per-column `replace`/`remove: true` decisions by target
table and column name after name mapping. Entries that match no selected column
are rejected. Strict mode analyzes every DEFAULT and then stops preparation with
all open findings. Copies of the configuration (pipeline, file export, staged
replacement, GUI settings) carry the section.

Dialect supports (2026-11-28): MySQL (`MySqlDefaultExpressionSupport`;
CURRENT_TIMESTAMP candidates use the column's fractional precision, other
expression defaults from 8.0.13 via the 8.0.19 dialect), MariaDB (from 10.2),
SQLite (host clock with `'localtime'` or UTC; candidates write the
`YYYY-MM-DD HH:MM:SS[.SSS]` text sqlapp stores) and Oracle (`SYSDATE`/
`SYSTIMESTAMP` on the server clock, `CURRENT_*`/`LOCALTIMESTAMP` in the session
zone; `TRUNC(...)` as a date at midnight). Bit string literals (`b'1'`,
`B'1'::"bit"`) are part of the model. `DefaultExpressionSupport.storedKind`
lets a dialect describe product types the shared type cannot, such as MySQL
`TIMESTAMP` (an instant). A date-only DEFAULT in a date/time column is reported
as requiring action rather than translated as the current time. Verified with
docker tests: MySQL 8.4 to PostgreSQL 17, SQL Server definitions to MySQL 8.4
and Oracle, MariaDB 11.8 to SQLite, Oracle 26ai Free to PostgreSQL 17.

Fixed along the way: the MySQL reader doubled the quoting of BIT defaults
(`b'1'` was read as `b'b''1'''`); `ColumnMigration.convert` with a source
dialect now applies target type rules to a copy detached from the source
table, so type names are not resolved with the source dialect.

GUI (2026-11-28): sqlapp-swing shows `Plan.defaults()` for direct and file
reviews and direct results in a read-only **Column defaults** tab
(`TransferDefaultConversionTabs`). Each row is Open (blocking finding), Review
(approximate, override or differences) or OK, with source and target text,
differences, transfer impact and findings, and a status filter. Warnings
classify the two coded prefixes with next actions, and the summary counts them
(`TransferDefaultConversionNotice`). File import outcomes carry only the coded
warnings, so they get the classification and counts but not the table.

Generated UUIDs (2026-11-29): `DefaultExpression.GeneratedUuid` carries
`UuidSemantics` (version: RANDOM, TIME_BASED, TIME_ORDERED, PRODUCT_SPECIFIC;
form: NATIVE, TEXT, HEX, BINARY; letter case for text forms). Dialects name
their generator functions; `UuidExpressions` understands representation
wrappers for all dialects (LOWER/UPPER, REPLACE(x,'-',''), HEX/RAWTOHEX,
UNHEX/HEXTORAW, UUID_TO_BIN with the swap flag, UUID_SEND, CAST, CONVERT and
`::type`), and expressions built in other ways are recognized by matching the
dialect's own candidates token for token.

- The stored form comes from `storedUuidForm(Column)`: the shared UUID type is
  NATIVE, except MySQL/MariaDB (BINARY(16)), Oracle (RAW(16)) and SQLite (BLOB),
  which store it as BINARY. Character columns of 36 or more characters are TEXT,
  of 32 to 35 HEX; binary columns of 16 or more bytes are BINARY.
- A native value stored in a character column becomes text in the source
  product's case (SQL Server upper, others lower). Hexadecimal text in a wide
  character column stays hexadecimal on the target.
- Candidates are ranked by generation method, then letter case, then list
  order. Product-specific layouts of different products never match.
  Differences: UUID_VERSION (WARNING), UUID_TEXT_CASE (INFO),
  UUID_TEXT_FORMAT (WARNING, only when a narrower target forces 32 digits).
  Compound expressions add FUNCTION_SEMANTICS (WARNING); see the implementation
  status.
- Candidates: SQL Server `newid()`/`newsequentialid()` and CONVERT forms;
  PostgreSQL 13+ `gen_random_uuid()`, 18+ `uuidv7()`, with `::text`, `replace`
  and `uuid_send`; MySQL 8.0.13+ `uuid()` (version 1) and `uuid_to_bin(uuid()[,1])`;
  MariaDB 10.2+ `uuid()` with `unhex(replace(...))`, 11.8+ `uuid_v4()`/`uuid_v7()`;
  Oracle `SYS_GUID()`, `RAWTOHEX` and a REGEXP_REPLACE text form; SQLite
  `randomblob(16)`, `hex` and a version 4 text expression.
- No candidate (PostgreSQL before 13, MySQL before 8.0.13, a column that cannot
  hold a UUID) leaves the DEFAULT unresolved with DEFAULT_NO_CANDIDATE or
  DEFAULT_TARGET_TYPE.
- Verified on real databases (dockerTest): SQL Server → PostgreSQL, MySQL,
  MariaDB, SQLite; PostgreSQL → SQL Server; Oracle → PostgreSQL; SQL Server
  definitions → Oracle. Inserted values are checked for format, case and
  version digit.

Mappings (2026-11-29): `DefaultValueMigration.Options` carries `Mapping`
entries. `Mapping.Expression(source, target)` replaces a whole DEFAULT that
matches token for token (`DefaultExpressionTokens.sameTokens`);
`Mapping.Function(source, target)` renames a single call, matching qualified
names by trailing parts and copying the arguments. Order of precedence: column
`Override`, same-product preservation, mappings (first match), automatic
conversion. A mapping also applies when the source dialect is unknown. The
outcome is `MAPPED` with `UNCHECKED` verification and an INFO
`DEFAULT_MAPPED` finding, so strict mode accepts it. Transfer jobs read them from
`defaultConversion.expressions` and `defaultConversion.functions`
(`TransferJobConfiguration.DefaultMapping`); invalid or duplicate sources are
rejected when the job is read, and unmatched mappings are ignored. The GUI shows
mapped defaults with status Review.

Difference policies (2026-11-29): `Options.severities` maps a `Difference` to a
severity and takes precedence over `strict` and the default severity
(`Options.severity(Difference)`). Whenever a converted result carries an
unresolved finding, whether from `strict` or from a policy,
`DefaultValueMigration.convert` withholds the target expression: the outcome
becomes REQUIRES_ACTION, the differences stay, and an UNRESOLVED
`DEFAULT_CANDIDATE_WITHHELD` finding names the candidate. This changes strict
mode, which previously kept the candidate text while reporting it as
unresolved, so "open" consistently means "not in the target SQL". Transfer jobs
read `defaultConversion.differences`; an empty map is the same as none.

GUI decisions (2026-11-29): `Result.candidateExpression` and
`TransferDefaultConversion.candidateExpression` keep the withheld translation.
The Column defaults tab shows it and, for direct transfer reviews, saves
**Use candidate**, **Replace…** or **Remove DEFAULT** for the selected column
through `TransferJobConfiguration.withColumnDefault`, which replaces an existing
decision for the same column and keeps the other settings. The write uses the
job's fingerprint, so a concurrent change is rejected rather than overwritten.
File import reviews stay read-only because packages cannot be edited.

Sequences (2026-11-29): `DefaultExpression.SequenceNextValue(schema, name)`
is recognized by SQL Server/MariaDB (`NEXT VALUE FOR`), PostgreSQL
(`nextval('...'::regclass)`), Oracle (`[schema.]name.NEXTVAL`) and MariaDB
(`nextval(...)`); unquoted names fold to the product's case. Targets render it
with `DefaultExpressionSupport.sequenceNextValue` (SQL Server 2012+, Oracle 12c+,
MariaDB 10.3+, PostgreSQL); others return null and the DEFAULT is
DEFAULT_SEQUENCE_UNSUPPORTED. `Options.sequenceSchema` makes the reference use the
target schema; same-product preservation is skipped when that changes the schema.
Conversion is CONVERTED_EXACT with UNCHECKED verification and an INFO
DEFAULT_SEQUENCE finding.

In transfer, `TransferSequences` reads only the sequences that selected tables'
DEFAULTs reference in the source schema into the captured Schema, checks which
exist in the target schema, and plans `CREATE SEQUENCE` (start = the source's
next value, taken from the reader's `lastValue`) before the table statements.
References elsewhere are DEFAULT_SEQUENCE_UNAVAILABLE. `Plan.sequences()`
(`TransferSequence`) records action, increment, source next value and the using
columns; existing target sequences are `[SCHEMA_SEQUENCE_EXISTING]` warnings, and
`TransferSequences.differences` compares their increment, limit in the direction of
travel (clamped to the BIGINT range) and CYCLE with the source (2026-11-30).
After the copy, `TransferGeneratedKeySynchronization` calls
`GeneratedKeyCounters.synchronizeSequence`, which raises the sequence to the
later of the source's next value and the largest copied key plus the increment,
never back, through `GeneratedKeyCounterProvider.sequenceNext`/`restartSequence`
(PostgreSQL setval, SQL Server/MariaDB `ALTER SEQUENCE ... RESTART WITH`,
Oracle 18c+ `RESTART START WITH`). Verified on real databases: SQL Server →
PostgreSQL, PostgreSQL → SQL Server and SQL Server → MariaDB end to end
(including copied NULLs staying NULL under a DEFAULT), SQL Server → MySQL with
the sequence DEFAULT left unresolved, and Oracle for creation, DEFAULT and
restart.

GUI and related fixes (2026-11-29): a read-only **Sequences** tab
(`TransferSequenceTabs`) joins `Plan.sequences()` with the synchronization
results, and the Summary notes the sequences to create. Between products,
`APPLY_DIFFERENCES` no longer re-creates constraint indexes
(`AbstractAlterTableFactory.isConstraintIndexOnly`) and keeps target-only details
(vendor options, ids, table spaces, index types, NOT DEFERRABLE, natural NULLS
order) so unchanged keys are not dropped and added again. NULLS FIRST/LAST is
dropped for targets without `Dialect.supportsIndexNullsOrder()` (PostgreSQL → MySQL
CREATE TABLE previously failed). MySQL/MariaDB `insertMethod: AUTO` falls back to
JDBC batches when `LOAD DATA LOCAL INFILE` is refused; NATIVE reports
`LOCAL_FILE_LOAD_DISABLED`.

Compound expressions, phase 1 (2026-11-30): a DEFAULT that no single rule
recognizes goes to `DefaultExpressionRewriter`, a recursive-descent parser over
`DefaultExpressionTokens` (`+ - ||`, then `* / %`, unary signs, `::` casts,
primaries). Each part becomes target SQL or stops the conversion with the part
named in DEFAULT_UNRECOGNIZED ("no translation for dateadd()").

- Operands carry a kind (TEXT, NUMBER, UNKNOWN), whether they can be NULL and
  whether they are integers. `+ - * / %` need NUMBER on both sides; `||` and
  SQL Server text `+` need TEXT; mixing them without parentheses stops.
- Product traits are `DefaultExpressionSupport` methods: `currentUser`,
  `concatenate(operands, ignoreNull)` (returns whether the target really ignores
  NULL), `pipesConcatenate`, `pipesIgnoreNull`, `plusConcatenatesText`,
  `concatFunctionIgnoresNull`, `emptyStringIsNull`, `characterLengthFunction`,
  `lengthCountsBytes`, `substringFunction`, `ceilingFunction`,
  `roundNeedsDigits`, `modulo`, `integerDivisionTruncates`, `expressionDefault`
  (MySQL and SQLite wrap the expression in parentheses).
- Function catalog: the current user (`suser_sname`, `current_user`, `user`, …),
  UPPER, LOWER, TRIM, LTRIM, RTRIM, REPLACE, SUBSTRING/SUBSTR, LEN/LENGTH/
  CHAR_LENGTH, COALESCE (ISNULL, IFNULL, NVL), ABS, FLOOR, CEILING/CEIL, ROUND,
  MOD and CONCAT. Job function mappings rename calls anywhere and make the
  outcome MAPPED (UNCHECKED).
- Differences in behavior are the new kind FUNCTION_SEMANTICS (WARNING,
  translation): user names, NULL operands of concatenation, LEN trailing
  spaces, MySQL LENGTH bytes, integer division, ISNULL result type, Oracle `''`.
  Without one the outcome is CONVERTED_EXACT, otherwise
  CONVERTED_APPROXIMATE; strict and `differences` apply as elsewhere.
- MySQL 8 COLUMN_DEFAULT escapes quotes and backslashes in expression defaults;
  `MySqlColumn800Reader` now unescapes them, so same-product DDL is also valid.
  The `_utf8mb4'…'` introducer is read as a string literal.

Phase 2, date arithmetic (2026-12-01):

- A term that is not a catalog function or keyword is offered to
  `sourceSupport.parse`; a CurrentTime is converted by the same `temporal()` as
  a whole DEFAULT, for the target column, and its differences and diagnostics
  join the compound result. A term without a candidate stops the conversion
  with the temporal finding's message.
- New operand kinds TEMPORAL (with the target column's TemporalKind) and
  INTERVAL (a list of unit/amount parts). Readers: `DATEADD(unit, n, t)` (in
  DATEADD `m` is months; in interval text it is minutes), `INTERVAL '30 days'`,
  `INTERVAL '30' DAY(3)`, `INTERVAL 30 DAY`, PostgreSQL `'1 day 02:30:00'::interval`,
  `DATE_ADD`/`DATE_SUB`/`ADDDATE`/`SUBDATE`, `ADD_MONTHS`, and `t ± n` when
  `numberAddsDays()` (SQL Server, PostgreSQL, Oracle; MySQL `now() + 1` is
  numeric and stops). Quarters are 3 months, weeks 7 days; milliseconds and
  compound MySQL units stop.
- Writer: `DefaultExpressionSupport.dateAdd(sql, kind, unit, amount)` per part.
  Default `t ± INTERVAL 'n' UNIT`; SQL Server `DATEADD`; PostgreSQL whole days on
  DATE as a number, other units on DATE cast back to date; MySQL
  `INTERVAL n UNIT`; Oracle `INTERVAL 'n' UNIT(p)` with p ≥ digits and
  `ADD_MONTHS` for months/years; SQLite none.
- `addMonthsKeepsMonthEnd()` (Oracle) against the source's ADD_MONTHS gives a
  FUNCTION_SEMANTICS note.
- Verified on real databases: SQL Server → PostgreSQL, MySQL → PostgreSQL,
  Oracle → PostgreSQL, SQL Server definitions → MySQL 8.4 and Oracle 23.

Still open (DATEDIFF and casts followed on 2026-12-06): DATEDIFF units other
than day, month and year, the difference of two date/times other than
PostgreSQL dates, CASE with results of different types, and date arithmetic whose current date is stored in a date/time
column (DEFAULT_DATE_IN_DATETIME applies to the term).

CHECK conditions (2026-12-04): CREATE_MISSING between products copied CHECK
conditions verbatim, so SQL Server → PostgreSQL/MySQL (`len()`) and PostgreSQL →
SQL Server (`= ANY (ARRAY[...])`, `~~`, `::bpchar`) failed at CREATE TABLE
without a review finding.

- `DefaultExpressionRewriter.rewriteCondition` adds a condition grammar on top
  of the expression grammar: OR, AND, NOT, comparisons (`= <> != < > <= >=`),
  IS [NOT] NULL, [NOT] IN, [NOT] BETWEEN, [NOT] LIKE [ESCAPE], PostgreSQL `~~`
  / `!~~`, `= ANY` / `<> ALL (ARRAY[...])` (the array is one bracketed token,
  re-tokenized). Parentheses parse a condition. Column names resolve against
  the target columns and are written with `Dialect.quote`; their kind comes
  from the data type. Literals use a VARCHAR column. A boolean column compared
  with 0/1 or TRUE/FALSE gets `booleanLiteral`, and a bare boolean column in
  AND/OR becomes `column = TRUE`.
- Notes: text comparison collation (once per condition), LIKE `[...]`
  (`likeCharacterClasses()`, SQL Server), plus the expression notes.
- `CheckConditionMigration.convert` (same product: unchanged) and
  `equivalent` (comparable form: IN as sorted OR equalities, BETWEEN as two
  comparisons, OR terms sorted, then parentheses, spacing and case dropped).
- Transfer: `TransferCheckConversions.apply` after the DEFAULT conversion, on the
  remapped tables (table constraints and column checks). Unresolved → removed
  from the DDL and `[SCHEMA_CHECK_UNRESOLVED]`; differences →
  `[SCHEMA_CHECK_CONVERTED]`; both through the compatibility policy.
  APPLY_DIFFERENCES between products calls `keepEquivalentChecks` so a
  re-review plans no CHECK change.
- Verified on real databases: SQL Server → PostgreSQL and MySQL 8.4 (converted
  constraints reject violating rows), PostgreSQL → SQL Server, and a second
  APPLY_DIFFERENCES review with no CHECK statements.

Triggers (2026-12-06): not converted. `TransferDependentObjects.describe`
adds timing and events, row or statement level (SQL Server table triggers
are statement level; schema files from before the reader fix below may record
ROW), the
function a PostgreSQL trigger executes, the tables the body writes (INSERT
INTO, UPDATE, DELETE FROM, MERGE INTO; those not transferred are named), and
between products the use of SQL Server's inserted/deleted tables and MySQL's
lack of statement-level triggers.

SQL Server triggers (2026-12-06): `SqlServer2005TriggerReader` recorded table
triggers as ROW; they fire once per statement and now read as STATEMENT.
`SqlServer2005CreateTriggerFactory` wrote `FOR EACH ROW` and no `AS` before
the body, which SQL Server rejects; it now writes `AS`. `SqlServerUtils
.getTriggerStatement` started the body after the last `CREATE` and at an `AS`
inside a name (`trg_ascii`); it now takes the first `AS` word after `CREATE
... TRIGGER`. Verified on SQL Server 2022 (`SqlServer2022MetadataReaderTest
.triggerRoundTrip`): a trigger read, dropped, created from the generated SQL,
and run by one INSERT of two rows writes both. `TriggerRoundTripTest` does
the same on PostgreSQL 17, MySQL 8.4, MariaDB 11.8, SQL Server 2022 and Oracle
23: row and statement triggers, BEFORE/AFTER/INSTEAD OF, INSERT/UPDATE/DELETE,
bodies of several statements and WHEN conditions are read, dropped, created
from the generated SQL and run. Those products needed no change.

View set operations and subqueries (2026-12-11): `ViewQueryMigration`
converts each branch of UNION/INTERSECT/EXCEPT/MINUS on its own, and replaces
each `(SELECT ...)` in a clause with a placeholder the rewriter reads as a value,
an IN list or `EXISTS (...)`; the subquery is then converted with the outer
names in scope (correlated subqueries) and put back, in parentheses when it
was a lone operand. Expressions need names only in the view's own select list.
`cond IS [NOT] TRUE/FALSE` (MySQL writes NOT EXISTS so) is kept where the
target has it (`supportsBooleanTests`: PostgreSQL, MySQL) and otherwise
written as the condition or NOT, noted unless the condition is EXISTS.
Verified on real databases: SQL Server views with UNION ALL, a scalar subquery
and a correlated EXISTS created on PostgreSQL 17; the same from PostgreSQL to
MySQL 8.4 and back from MySQL's stored definitions to PostgreSQL.

Oracle CLOB binding and partition query count (2026-12-12): the generic CLOB
and NCLOB handlers bind a String with `setObject(value, Types.CLOB)`, which the
Oracle 23.26 driver rejects with ORA-17004; `OracleTextLobHandler` binds a
character stream (`OracleBulkUpsertTest.sustainsChunkedLobAndDuplicateLoad`
passes again). `OracleMetadataAuditAssertions` counted 10 queries against the
expected 9: the table query now joins ALL_PART_TABLES for the partition
compression; the count stays the same for one and several tables, so only the
expectation changed.

Oracle as transfer target (2026-12-12): Oracle connections report no catalog,
so the data job's `targetTable` was `SCHEMA.table`, which
`BulkMigrationJobConfigurationResolver` completes with the source table's
catalog (a PostgreSQL database name); the target table was then "not found"
and every transfer to Oracle failed at the copy. The transfer writes
`.SCHEMA.table` for a target without a catalog, which the resolver reads as no
catalog. `BulkMigrationTargetValidator` asked `getIndexInfo` for exact
statistics; the Oracle driver then runs ANALYZE with the name unquoted (fails
for lower-case names, rewrites statistics); it asks for approximate ones now.
`TransferEmptyStrings` counts `''` per variable-length character column when
the target `emptyStringIsNull` and the source does not (SQL Server by
`DATALENGTH`, PostgreSQL/MySQL by `CHAR_LENGTH`), as `[DATA_EMPTY_STRING]`,
while the data job is written. A nullable column with empty strings gets the
column conversion `value == '' ? null : value`: the copy writes NULL, and
verification, which compares the converted source, treats `''` and NULL as
equal for that column only. NOT NULL, primary key and already converted
columns are reported under the compatibility policy. Verified
(`OracleSemanticsTransferTest`): PostgreSQL to Oracle 23 completes and verifies;
`''` in NOT NULL fails the copy as reported; in a nullable column it is copied
as NULL and the transfer completes and verifies; SQL Server `N''` counted, `N'  '` not; Oracle `DATE` with a time to
PostgreSQL keeps the time (timestamp).

Changed triggers, views and routines (2026-12-12): with no ALTER registered
for a Modified `Trigger`, `View`, `Function` or `Procedure`,
`SimpleSqlFactoryRegistry` returned the empty factory, so `generateDiffSql` and
the collection/schema diffs wrote nothing for a changed definition on SQL Server,
MySQL, H2 and others. `replacedOnChange` now returns a
`ReplaceDefinitionSqlFactory` (DROP of the original, CREATE of the target) when
CREATE and DROP are registered; `SqlServerReplaceDefinitionSqlFactory` writes a
single `CREATE OR ALTER` from 2016 SP1. Dialects with their own ALTER (Oracle,
DB2, Firebird, PostgreSQL routines) are unchanged. PostgreSQL DROP TRIGGER was
`DROP TRIGGER schema.name`, which PostgreSQL rejects; `PostgresDropTriggerFactory`
writes `DROP TRIGGER name ON schema.table`. Verified (`ChangedDefinitionTest`) on
SQL Server 2022 (view, trigger, function, procedure by CREATE OR ALTER), MySQL
8.4 (the four by DROP and CREATE) and PostgreSQL 17 (view and trigger): objects
read in old and new form, old form restored, generated SQL run, new behaviour
observed. SQL Server triggers recorded as ROW in old schema XML are left as they
are (not in use yet).

SQL Server column collations (2026-12-11): `columns2008.sql`, `columns2016.sql`
and `columns2025.sql` aliased `collation_name AS collation`, while
`SqlServer2000ColumnReader` reads `collation_name`, so SQL Server 2008 and later
column collations were never read (2005 and type columns were right). They are
read now. Between products `TransferCheckConversions.collations` removes column
and table collations and character sets from the planned tables (MySQL would
otherwise get `COLLATE Japanese_CI_AS` and fail with error 1273) and reports
`[SCHEMA_COLLATION]`, naming columns whose collation differs from the most
common one (`compatibility`, so ERROR policy stops on those).
`keepTargetDetails` keeps an existing target collation the plan leaves empty.
Verified on SQL Server 2022: a temporal table's `varchar COLLATE Japanese_CI_AS
NOT NULL` column widened and another column made nullable with the generated
ALTER; current and history tables keep the collation and nullability and
versioning stays on. `SqlServerSqlBuilder.collateDefinition` now writes a
character column's `COLLATE` in CREATE TABLE and ALTER COLUMN (where SQL Server
would otherwise reset the column to the database default), leaving out the
collation that equals the database default of a known catalog; without a
catalog, as in a transfer's source schema, every collation is written, so SQL
Server to SQL Server keeps the source collations exactly. Verified on SQL Server
2022 by dropping and recreating a table from the generated CREATE.

Dependent routines (2026-12-11): `TransferDependentObjects` also reads the
source procedures and functions (`getAllFull`, for the body) and lists, as
`[SCHEMA_DEPENDENT_OBJECT]`, each one whose statement or definition names a
transferred table: the tables used, the language, the tables written (the
trigger `WRITES` pattern, not transferred ones named) and the triggers that
`EXECUTE FUNCTION|PROCEDURE` it. Routines are not converted. Verified: a SQL
Server procedure and function, a PostgreSQL plpgsql function; a routine that
names no transferred table is not listed.

View queries (2026-12-06):

- `ViewQueryMigration.convert` splits a view's SELECT into clauses and FROM
  references and converts each expression and condition with
  `DefaultExpressionRewriter.rewriteQueryPart`, which reads `alias.column` and
  `schema.table.column` (the schema is dropped) and, in queries only,
  COUNT/SUM/AVG/MIN/MAX (AVG of integers is noted). `::type` casts read only
  known multi-word type names, so `'big'::text ELSE` parses.
- `TransferDependentObjects` appends the proposal to each
  `[SCHEMA_DEPENDENT_OBJECT]` view; views are read with their columns
  (`getAllFull`) so a view on a view can be converted.
- `ReaderUtils.getViewStatement` (SQL Server, Sybase) cut a definition at the
  last `AS`, so `COUNT(*) AS n` or `FROM t AS a` lost most of the query; it now
  cuts at the first `AS` after the view name.
- Verified on real databases: SQL Server views (WHERE, GROUP BY with ISNULL and
  CASE, a view on a view) proposed for and created on PostgreSQL 17;
  PostgreSQL views proposed for MySQL 8.4 and MySQL views for PostgreSQL, with
  the created views returning the source results. Oracle 23
  (`OracleExpressionMigrationTest`): SQL Server views (ISNULL, CASE, LEN,
  GROUP BY/HAVING) created on Oracle, and an Oracle view read from Oracle (NVL,
  DECODE, NVL2) created on PostgreSQL. Names keep the case the transfer
  creates them with: SQL Server's lower-case names quoted on Oracle, Oracle's
  upper-case names quoted on PostgreSQL.

NULL functions (2026-12-06):

- `nullif` is kept; Oracle `nvl2` and `decode` become CASE (`decode` with a
  NULL search writes `IS NULL`; a column or nullable search value is
  unsupported, since DECODE matches two NULLs). COALESCE/ISNULL/IFNULL/NVL now
  share `resultType` with CASE: arguments of different kinds are unsupported,
  and the integer and date/time kinds carry over.
- Verified on real databases (`NullFunctionMigrationTest`): Oracle NVL2,
  DECODE and NULLIF on PostgreSQL 17, MySQL 8.4 and SQL Server 2022; SQL Server
  ISNULL, COALESCE and NULLIF on PostgreSQL and MySQL.

CASE and IIF (2026-12-06):

- `DefaultExpressionRewriter.caseExpression` reads searched and simple `CASE`
  (the simple form is written as searched conditions through `compare`, so
  boolean columns and literals convert like other comparisons), and `iif` is
  `CASE WHEN c THEN a ELSE b END`. `caseNode` takes the results' common kind;
  results of different kinds (NULL and untyped results aside) are unsupported.
- Verified on real databases: SQL Server computed columns and CHECK with
  `CASE`/`IIF` → PostgreSQL 17 and MySQL 8.4, and SQL Server `DATEDIFF`, `CASE`
  and `IIF` in virtual columns, CHECKs and a DEFAULT on Oracle 23
  (`OracleExpressionMigrationTest`).

Date differences and casts (2026-12-06):

- `DefaultExpressionRewriter.datediff` reads SQL Server `DATEDIFF(unit, start,
  end)` (day, month, year) and MySQL `DATEDIFF(end, start)`; PostgreSQL
  `date - date` (`subtractsDatesToDays`) is a day difference. Targets write it
  with `DefaultExpressionSupport.dateDiff` as a count of boundaries; a target
  without one (default) leaves it unresolved. An ISO text literal operand
  becomes `dateLiteral` (SQL Server `CAST('...' AS date)`, others
  `DATE '...'`), and `DATE '...'` is read as a date.
- Casts to `date` (`::date`, `CAST`/`CONVERT`) of a date/time become
  `castToDate` (Oracle `TRUNC`); a cast of the current date/time is still read
  as one date/time term (`CONVERT(date, GETDATE())`), which the cast support of
  2026-12-05 had broken.
- DEFAULT casts use the target's type names (`CheckConditionMigration.typeWriter`).
  The current date/time inside a DEFAULT of a column that is not a date/time
  (`DATEDIFF(day, '2000-01-01', GETDATE())` on an int column) converts as a
  value of its own kind.
- Verified on real databases: SQL Server computed columns, CHECK and DEFAULT
  with `DATEDIFF` → PostgreSQL 17 and MySQL 8.4; PostgreSQL `date - date` →
  SQL Server.

Computed columns between products (2026-12-05):

- `DefaultExpressionRewriter` has a value mode (`rewriteValue`, used by
  `CheckConditionMigration.convertValue`) and reads `CAST(x AS type)`,
  `CONVERT(type, x)` (SQL Server; a style argument is unsupported),
  `CONVERT(x, type)` (MySQL; `USING` is unsupported) and `::` casts. Casts are
  written with `DefaultExpressionSupport.castType` (MySQL: `CHAR(n)`,
  `DECIMAL(p, s)`, `SIGNED`) or else the target's type definition; a text cast
  without a length uses the source's `defaultCastLength` (SQL Server 30).
- `TransferCheckConversions.apply` converts formulas. Without a translation the
  formula is removed (regular column, `[SCHEMA_COMPUTED_UNRESOLVED]`) and
  `TransferJobPreparationService` / `TransferFileImportService` list the column
  under the bulk task's new `writeComputedColumns`, so the copy writes and
  verifies its values; before, the copy skipped it and left it NULL.
  `Dialect.supportsVirtualGeneratedColumns()` (PostgreSQL before 18: false)
  makes a virtual column STORED.
- `unboundedDecimals` gives DECIMAL/NUMERIC columns without a precision the
  target's maximum (MySQL 65,30; SQL Server 38,19) when the target would
  render a fixed default (`NUMERIC(0,0)` on MySQL, `(18,0)` on SQL Server),
  `[SCHEMA_NUMERIC_PRECISION]`; `Dialect.declaresComputedColumnType()` (SQL
  Server: false) skips computed columns whose type follows the expression. The
  SQL Server bulk copy sends such values with precision 38 and scale 19 instead
  of the rejected precision 0.
- Verified on real databases: SQL Server → PostgreSQL 17 and MySQL 8.4, and
  PostgreSQL → SQL Server and MySQL, with copied and newly inserted rows.

Not yet implemented: expressions in other objects such as triggers, and a
REQUIRES_DEFAULT impact for paths that omit columns (none exist in transfer
today).
PostgreSQL DATE candidates use `CURRENT_DATE` rather than the existing
`getCurrentDateFunction()` text, whose semantics are the same.

Mapped column names and index predicates (2026-12-05):

- `ExpressionIdentifiers.rename(sql, renames, quote)` renames identifier tokens
  that name a renamed column (not before `(` or `.`), keeps everything else as
  written, and returns `null` for unreadable text. `TransferNameMappingProjection`
  applies it to CHECK conditions (table and column level), column formulas and
  index WHERE predicates, quoting with the source dialect.
- `CheckConditionMigration.convertIndexPredicate` converts index predicates; the
  rewriter's `computed` flag (a call, operator, current user/time) makes it fail
  where `indexPredicateAllowsExpressions()` is false (SQL Server).
- `Dialect.supportsPartialIndexes()` (PostgreSQL, SQL Server 2008+, SQLite by
  version). Without it, `TransferCheckConversions` removes a unique filtered
  index (`[SCHEMA_INDEX_PREDICATE_UNRESOLVED]`) and drops the predicate of a
  non-unique one (`[SCHEMA_INDEX_PREDICATE_DROPPED]`); previously MySQL and
  others silently created the index without the predicate.

APPLY_DIFFERENCES between products, both directions (2026-12-05):

- `keepEquivalentChecks` also keeps an existing filtered-index predicate that is
  `equivalent` to the planned one; before, SQL Server and PostgreSQL targets got
  DROP INDEX / CREATE INDEX on every review.
- `keepTargetDetails` treated only PostgreSQL as the source of the reported
  defaults (NOT DEFERRABLE, ASC NULLS LAST / DESC NULLS FIRST). With a
  PostgreSQL target and another source, the existing values are now taken
  as well, so keys, CHECK constraints and indexes are not dropped and added
  again (verified SQL Server → PostgreSQL with a mapping file).
