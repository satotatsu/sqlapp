# Oracle Dialect compared with the PostgreSQL Dialect

Reviewed: 2026-10-15. The comparison is not about the number of database-specific SQL constructs. It covers the shared Schema model, metadata reading, DDL regeneration, version separation and the state of the tests.
It is based on source code, unit tests and the real Docker databases named in each section. Real-database compatibility with every Oracle version has not been verified.

The dated "remaining work" and "not verified" items describe the state at the time they were recorded. Later implementation and Docker verification results are in the
2026-10-18 and 2026-10-19 sections of the [history](oracle-dialect-parity-history.md). The basic comparison is kept separate from advanced Oracle-specific extensions.

## Comparison results

### Main limitations that remain (2026-10-19)

The items below are Oracle-specific extensions that the current implementation deliberately restricts. They do not mean that
general composite SPLIT/MERGE, compression maintenance or simple IOTs, which later dated sections implemented, are unsupported.
Read "not supported" in older dated sections as the state at that time.

- ADD for a composite HASH parent. This is a different path from ADD/COALESCE for HASH subpartitions.
- Restoring the routing of a parent SPLIT/MERGE that has multiple RANGE/LIST subpartition keys, and parent MERGE with a bounded last subpartition.
  This is a separate limitation from multi-column RANGE ADD and simple/IOT SPLIT/MERGE.
- Arbitrary editing of individual physical attributes during maintenance, mixed compression in parent SPLIT/MERGE, and complex whole-IOT MOVE.
  The supported range of compression modes, PCTFREE and tablespace changes is described in each section and in the README.
- Arbitrary structured editing of the inside of objects stored as complete DDL, and automatic regeneration of prerequisite objects such as
  custom indextypes and Text preferences.
- An ONLINE guarantee, automatic rollback and resume for a whole maintenance plan that uses several DDL statements.

Real-database verification is limited to the cases named in each section on the owned Docker Oracle 23 and the pinned 26ai.
It does not confirm compatibility with every Oracle version and option, nor behavior under concurrent DML load or lock wait times, as a whole.

### Completion criteria and classification of remaining work as of 2026-10-17

The comparison is complete when, for the basic objects handled by the shared Schema, reading, re-CREATE, basic ALTER,
version boundaries and the behavior with insufficient catalog privileges have been checked, and the gaps found have been fixed.
Making every Oracle-specific construct structured and editable is not to keep being added to the completion criteria of the basic
comparison with PostgreSQL. Earlier "remaining work" lists also included advanced Oracle-specific extensions.

- Confirmed defects on the basic path: this round fixed the missing partition generation call in ordinary CREATE TABLE,
  VALUES IN for LIST, empty subpartition parentheses and the missing HASH subpartition count.
- Not supported, as advanced extensions: composite HASH parent ADD, composite SPLIT/MERGE, advanced physical attribute editing,
  complex IOT MOVE, structured editing inside opaque DDL, and diff maintenance of LIST with multiple keys or expressions.
- Needs a prerequisite model design: automatic regeneration of custom indextypes, Text preferences and similar.
  This involves a common representation of INDEXTYPE and similar objects, dependency order and de-duplication of shared prerequisites, so it is kept separate from ordinary index DDL regeneration.
- Remaining verification: a round trip of read, then CREATE/ALTER on a real Oracle. Connecting to an external database was not approved and was not done.

Passing unit tests alone does not establish overall parity. Completion reports are judged by the results of checking the basic
paths and by the concrete unsupported scope, not by the number of constructs added.

| Area | Oracle implementation status and this review |
| --- | --- |
| Version resolution | `OracleDialectResolver` has branches from old versions up to 26ai. The existing `23.26` boundary for 26ai is kept. |
| Tables, columns, constraints, indexes | Dedicated readers and SQL factories exist. Checked the 11g/12c/23ai difference readers and the bulk completion of indexes and partitions. This confirms existence; it does not establish parity for every option. |
| Views, materialized views | Supports duality view completion for 23ai/26ai, CREATE/REFRESH and basic settings for mviews, and keeping complete DDL from 10g on. Structured editing of advanced settings and real-database verification remain. |
| Sequences | Uses the common Schema model, with separate queries for scale/session from 18c on. Existing unit tests. |
| Functions, procedures | On the path that, as in PostgreSQL, must keep regeneration information, fixed the loss of Oracle argument defaults and headers. |
| Triggers | PostgreSQL keeps the owning schema and the definition. Fixed the missing schema, lost header, invalid statement-level trigger SQL, missing condition and missing disabled state for Oracle. |
| Oracle-specific objects | Readers/factories exist for package/type/synonym/db link/dimension and others. PACKAGE/TYPE and each BODY keep the complete source DDL; fixed the missing header and named END and the doubled CREATE. A count comparison with PostgreSQL-specific extension/publication and similar is not used to judge missing features. |
| Bulk processing | Existing insert/upsert/set-based snapshot providers and unit tests. No change this round. |
| Domain | Supports 23ai/26ai single-column and multi-column domains, 26ai Flexible associations, keeping complete DDL, and the dependency order of CREATE/ALTER/DROP. Structured ALTER is limited to DISPLAY/ORDER and object annotations; changes to the type, constraints or the complete definition are explicitly rejected. |

## Fixed regeneration paths

`OracleFunctionReader` and `OracleProcedureReader` store the existing bulk `ALL_SOURCE` result as
complete `CREATE OR REPLACE` DDL in `definition`.
A default expression cannot be restored from `ALL_ARGUMENTS.DEFAULTED`, so argument defaults are not guessed as
`NULL`. Instead the argument keeps `specifics.DEFAULTED=true`, and the exact expression is regenerated
from the definition of the whole routine. `AUTHID`, SQL macros, named END and similar also stay in the source.
If the source cannot be read, reading fails with an exception that names the object.

The Function/Procedure CREATE factories accept complete DDL and still accept user definitions that start with the traditional
`FUNCTION ...` / `PROCEDURE ...`.
There is no change to public methods, module dependencies or configuration formats. In Schema XML that was read,
the main regeneration information of these routines moves from `statement` to `definition`.
To change identifiers or arguments in a definition, the definition itself must also be updated.

`OracleTriggerReader` sets `OWNER` and keeps complete CREATE DDL built from `DESCRIPTION`, `WHEN_CLAUSE` and `TRIGGER_BODY`.
This stores the headers of `UPDATE OF`, `REFERENCING`, `WHEN`, compound triggers and
database event triggers without forcing them into the generic model. A failure to read the definition is reported explicitly.
The CREATE factory uses this definition and, for a disabled trigger, generates a following `ALTER TRIGGER ... DISABLE`.
Statement-level triggers generated from the model do not generate `FOR EACH STATEMENT`, and row-level conditions are generated with `WHEN`.
Renaming and changing the enabled state are returned as separate ALTER operations, following Oracle syntax.

All of these changes are within what is inherited from the basic Oracle Dialect; no new catalog columns or version-specific SQL were added.
There is no additional SELECT per object either.

## Verification

- `OracleRoutineRecreationTest`: regeneration of default expressions, AUTHID and named END with the basic Dialect, 11gR2, 19c, 21c, 23ai and 26ai, Schema XML round trip, traditional definitions, and missing source.
- `OracleTriggerRecreationTest`: keeping the owner, header, body and disabled state, Schema XML round trip, and generating row/statement triggers from the model.
- `OracleTriggerFactoryTest`: the existing CREATE, and the two operations of rename followed by disable.
- Ran the unit tests of the whole Oracle module with Java 21 and the repository Gradle Wrapper.
- The test task of the PostgreSQL module succeeded (UP-TO-DATE). Real-database tests were not run this time.
- The Command tests related to Oracle migration assessment and the Oracle-related tests of the Gradle plugin also succeeded.

Commands run (`--gradle-user-home .gradle-user-home` was given to each command):

```powershell
.\gradlew.bat :sqlapp-core-oracle:test
.\gradlew.bat :sqlapp-core-oracle:test :sqlapp-core-postgres:test
.\gradlew.bat :sqlapp-command:test --tests 'com.sqlapp.data.db.command.migration.assessment.*Oracle*' :sqlapp-gradle-plugin:test --tests 'com.sqlapp.gradle.plugins.*Oracle*'
```

The first Wrapper download failed because of network restrictions and was obtained on an approved rerun.
The first compilation of the added tests needed a fix to a factory getter method name and succeeded on rerun.
The short `*Oracle*` filter in the consumer tests was expanded to directory names on Windows and failed to select tasks,
so the tests were rerun with fully qualified class name filters and succeeded.

Overall parity, including modeling of advanced data use case domains, details of duality views, behavior that depends on privileges, and DDL execution on a real database,
cannot be confirmed from these unit test results alone. Separate real-database verification with the existing
`sqlapp-core-dialect-test/src/dockerTest` is needed.

## Change history

The dated implementation and verification records were moved to [Oracle Dialect compared with the PostgreSQL Dialect: history](oracle-dialect-parity-history.md).
Each entry describes the state at the time it was recorded and may be superseded by later entries.

## Earlier Oracle specification references

- [ALL_ARGUMENTS](https://docs.oracle.com/en/database/oracle/oracle-database/26/refrn/ALL_ARGUMENTS.html): DEFAULTED only says whether there is a default; DEFAULT_VALUE is reserved for future use.
- [ALL_TRIGGERS](https://docs.oracle.com/en/database/oracle/oracle-database/18/refrn/ALL_TRIGGERS.html): DESCRIPTION is for rebuilding the creating statement; TRIGGER_BODY is the body.
- [ALTER TRIGGER syntax](https://docs.oracle.com/en/database/oracle/oracle-database/19/sqlrf/img_text/alter_trigger.html): RENAME and ENABLE/DISABLE are separate alternatives.
