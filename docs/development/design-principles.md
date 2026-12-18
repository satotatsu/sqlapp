# Design principles and agreed decisions

[Documentation index](../README.md) · [Development index](README.md)

Status: living record of maintainer decisions. Updated: 2026-12-11.

This page records cross-cutting rules and decisions that are not obvious from the
code. Humans and AI agents should read it before changing behavior. Where a rule
here is more specific than a general instruction in `AGENTS.md`, this page wins;
when a requested change contradicts a rule here, point out the conflict and ask
instead of choosing silently. Feature specifications in this directory hold the
detailed decisions for each feature; this page only collects the ones that apply
across features or that are easy to get wrong.

When the maintainer agrees on a new cross-cutting decision, add it here with its
month, and update or remove entries that it supersedes.

## Product direction

- sqlapp is a general-purpose database tool. Migration between databases and from
  legacy systems is the current main target, not a limit on scope. (2026-12)
- Safety basics such as DDL risk diagnostics, drift checks, rehearsal, reference
  data diffs and CI reports belong in the open-source feature set. Differentiation
  comes from breadth of supported databases and one consistent path from
  migration to verification, not from gated features. (2026-12)
- Operational features such as partition maintenance run primarily from
  `sqlapp-command` and Gradle, including scheduled (cron) runs. `sqlapp-swing`
  makes features easier to use; it may also run them but is not the primary
  execution path. (2026-12)

## Performance

- Performance is a first-class requirement. Prefer set-based and allocation-aware
  implementations, and avoid N+1 metadata queries (see `AGENTS.md`).
- Schema object names are interned with `String.intern()` on purpose to reduce
  memory use for large schemas. Do not remove the interning as a cleanup. (2026-11)

## Ranges are half-open

Ranges are treated as `min <= x < max` throughout, following how dates are
naturally expressed. The upper bound is exclusive. For example, test data
generation with `minValue` 1 January and `maxValue` 1 March produces dates up to
28 or 29 February. Apply the same convention to new range settings unless a
database or external format dictates otherwise, and document any exception.
(2026-12)

## Value conversion

The converters in `com.sqlapp.data.converter` are used heavily, and their policy
is to convert whenever a reasonable value exists rather than reject input.
(2026-11)

- `BooleanConverter` treats `BigDecimal("1.00")` as `true`.
- Integer converters (`Byte`, `Short`, `Integer`, `Long`) throw only for values
  outside the target range. Truncating a fractional part remains allowed, because
  callers sometimes pass floating-point values on purpose.
- Converting an interval string to `Duration` must not drop days. When the value
  contains years or months, still convert as far as possible.
- `Instant` to `Duration` keeps its current behavior.
- String output of date and time values includes milliseconds only when they are
  non-zero.

## Data type and value semantics

- `Column.length` follows the database's own semantics: characters or bytes,
  depending on the type and database. Byte counts are stored separately in
  `octetLength`. (2026-11)
- `TIME WITH TIME ZONE` and `TIMESTAMP WITH TIME ZONE` values are `OffsetTime` and
  `OffsetDateTime`, handled in shared core for all dialects. Values without zone
  information are interpreted in the JVM default time zone, which must remain
  configurable, not in fixed UTC. See [time zone values](time-zone-values.md).
  (2026-11)
- `Sequence` `lastValue`, including identity `lastValue`, means "the next value
  to be issued" in every dialect. It is excluded from the default schema diff;
  a full comparison can include it. After a transfer, sequence counters are
  synchronized by default; for Db2 only when the migration settings request it.
  (2026-11)
- When migrating a value that exceeds the target type's maximum precision (for
  example `DATETIME2`), round it to the maximum precision. (2026-11)

## Migration behavior

- The schema diff never infers a column rename by default
  (`ColumnRenameDetection.NONE`): a removed and an added column are a DROP and an
  ADD, in generated SQL and in DDL risk diagnostics. A wrong guess would keep old
  values in a column with a different meaning, and most databases cannot add a
  column in the middle of a table. `INFER` keeps the previous positional matching.
  `EXPLICIT` renames only the pairs declared in a separate YAML file, never in
  Schema XML, which an export from the database cannot carry; see
  [column rename declarations](../gradle-plugin/column-renames.md). (2026-12)
- Partitions are maintained with a partition policy (`planPartitionMaintenance`,
  `applyPartitionMaintenance`), not with the schema diff. By default the schema
  diff leaves out the partitions of a partitioned table that exists on both
  sides, so it never creates, changes or drops them; `comparePartitions` on
  `DefaultSchemaEqualsHandler` compares them. A new partitioned table is still
  created with its partitions, and the partition key is still compared.
  (2026-12)
- The goal of migration is to arrive, not to be perfectly strict. Convert
  automatically, including approximations; report semantic differences; continue
  past warnings; carry unsupported items through to the summary; and require the
  remaining items to be reviewed before cutover. (2026-11)
- Never confuse "approximate or omit and continue" with "guarantee equivalence".
  Any guarantee that is lost must be reported. (2026-12)
- Keep ordinary `CREATE` generation strict. Perform conversions for heterogeneous
  migration at the boundary where the target candidate Schema is built, and
  retain the original Schema. (2026-12)
- Database-specific default value expressions stay in their original form in the
  Schema XML `defaultValue` and are converted when target DDL is generated. The
  function mapping should also be reusable for converting functions in triggers,
  procedures and other database logic later. See
  [default value migration](default-value-migration.md). (2026-11)
- Where a later run finds a staging table left after a failed `STAGED_REPLACE`
  publish, drop it automatically only when the previous outcome is known (for
  example rolled back); stop and require reconciliation when the outcome is
  unknown (for example `COMMIT_UNCERTAIN`). (2026-11)

## sqlapp Transform

- Transformations run in DuckDB first; execution inside the target database is
  added later. Transform serves both database-to-database and legacy migration.
  (2026-11)
- Follow dbt's design by default. When dbt has something worth improving, confirm
  with the maintainer before diverging. (2026-11)
- Model SQL must remain directly executable for checking. The short reference
  forms (`/*$ref*/` and `/*$source*/` placeholders) are recommended; the explicit
  form `/*$ref('name')*/` remains supported. (2026-12)
- Naming: user-facing introductions call the overall capability "Schema
  Modernization with Staged Migration". Specifications and technical text call
  the flow Staged Migration (Load, Transform, Publish through a work schema) and
  keep Transform as the name of its model-building stage. Class, API and Gradle
  task names are unchanged. (2026-12)
- See the [sqlapp Transform specification](sqlapp-transform-spec.md).
- Deliver PostgreSQL Transform as a small 1a executor, followed by 1b structural
  rebuild/recovery integration. Prefer database-native locks and transaction
  status over a new external recovery platform. Classify review findings as
  required now, deferred or unsupported; expanding delivery gates needs a
  concrete use case and maintainer agreement. (2026-12)
- PostgreSQL Transform has a feature-level minimum of PostgreSQL 10 for native
  transaction-status lookup. This does not remove older PostgreSQL Dialects or
  their metadata/SQL support; implement and report the feature gate separately.
  (2026-12)

## Supported version boundaries

Do not add or keep code paths only for these versions:

- SQL Server Compact Edition is not supported. (2026-11)
- SAP HANA 1.x is not supported; the target is HANA 2.0 and later. (2026-11)
- HSQLDB 1.x is not supported; the target is 2.0 and later. (2026-11)

The [compatibility matrix](../compatibility.md) is the reference for the versions
that are supported and how they were verified.

## Compatibility before 1.0

Until version 1.0 is released (the current version is in `gradle.properties`),
backward compatibility is not a priority. Prefer a correct design and correct
naming over preserving existing public APIs, configuration formats, Schema XML,
Gradle task and property names, or generated output. (2026-12)

- Incompatible changes that improve the design are allowed without a separate
  request. This does not permit unrelated changes.
- Deprecation periods, aliases for old names and compatibility layers are not
  required; prefer replacing the old form.
- Update every caller, dialect, fixture and document affected by the change in the
  same change.
- List every incompatible change in the completion report, and record it in
  [upgrading](../upgrading.md) when users of a published release must change
  their code or configuration.

Rules elsewhere that call an API "compatibility-sensitive" still require the
impact analysis they describe; before 1.0 they identify what to report, not what
to avoid. This section will be replaced when 1.0 is released.

## Working with AI

- Specifications are usually drafted with Codex and then cross-reviewed with
  Claude. Keep them in this directory with a `Status:` line that says whether
  they are proposed, approved, implemented or deferred.
- A proposed or approved specification is not evidence that an API exists. Check
  the implementation before using names from it.
- Start from the [AI reading guide](ai-guide.md) for reading order and the
  implementation and test map.
