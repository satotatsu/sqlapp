# Oracle Dialect compared with the PostgreSQL Dialect: history

[Oracle Dialect compared with the PostgreSQL Dialect](oracle-dialect-parity.md)

These are the dated implementation and verification records moved on 2026-12-11 from [Oracle Dialect compared with the PostgreSQL Dialect](oracle-dialect-parity.md). They are kept in their original order.
Each entry describes the state at the time it was recorded. It may be superseded by later entries or by the content of the original page.

## Follow-up: 26ai Duality Views and Domains

Added dedicated Catalog/Schema/View Readers and an SQL Factory Registry for Oracle26ai.
Added `LOGICAL_REPLICATION` to the existing bulk Duality View query; it was not added to the
23ai query. Oracle documentation lists this column from RU 23.6 on, but the existing
DialectResolver resolves 23.26 and later as 26ai, so this change is limited to the 26ai boundary.
It is not assumed that intermediate 23.x RUs are all supported.

```java
View view = new View("CUSTOMER_DV");
view.setSchemaName("APP");
OracleJsonDualityViewUtils.setJsonRelationalDualityView(view, true);
view.setStatement("SELECT JSON {'_id': c.ID} FROM CUSTOMERS c");
view.getSpecifics().put(OracleJsonDualityViewUtils.LOGICAL_REPLICATION, true);
// The Oracle26ai CREATE Factory generates AS ENABLE LOGICAL REPLICATION.
```

`false` means DISABLE; when unset, no clause is added. Invalid values, setting it on an ordinary view,
setting it on an older Dialect, and combining a complete `definition` with this option are explicit errors.
A Duality View that specifies only a complete `definition` generates that definition as it is.
Running the generated SQL needs prerequisite settings on the Oracle side, such as supplemental logging,
and sqlapp does not change database-wide settings automatically.

Additional fixes:

- An unnamed Domain CHECK no longer generates an invalid `CONSTRAINT CHECK`; only `CHECK` is generated.
- Domain annotations and Duality View completion match their targets by exact owner and name. The case of quoted identifiers is not confused.
- The 23ai/26ai ViewReaders use the 23ai ColumnReader, so column metadata such as VECTOR is not missed by the old Reader.

No public methods were removed, the shared Schema model and XML format did not change, and no new module dependency was added.
The existing `LOGICAL_REPLICATION` key is used. Invalid or unsupported settings that used to be ignored are now errors.
The query count stays at one for Duality completion and one for the Domain bodies plus one for annotations; no N+1 SELECT was added.

The added tests are `Oracle26aiDualityViewTest`, `OracleDualityMetadataTest`,
`OracleDomainCheckTest` and `OracleDomainAnnotationIdentityTest`.
They verify SQL generation, XML round trip, the boundary with older versions, configuration errors, matching of quoted identifiers and query counts.
All 119 Oracle unit tests and the Oracle-related Command/Gradle plugin tests listed earlier passed.
The added tests first failed because of the return type and type constants of the View inheritance API and a missing ResultSet mock; after the fixes they were rerun and passed.
Running replication on a real database has not been verified. Multi-column/flexible/enumerated Domains,
a complete model of multiple constraints, and the 26ai duality table/column details are still not supported.

Specification references:

- [ALL_JSON_DUALITY_VIEWS](https://docs.oracle.com/en/database/oracle/oracle-database/26/refrn/ALL_JSON_DUALITY_VIEWS.html)
- [CREATE syntax](https://docs.oracle.com/en/database/oracle/oracle-database/26/sqlqr/SQL-Statements.html)
- [Replication prerequisites](https://docs.oracle.com/en/database/oracle/oracle-database/26/sqlrf/alter-json-relational-duality-view.html)

## Follow-up: multiple named Domain CHECKs

Removed the processing in Oracle's `useCaseDomains.sql` that narrowed CHECKs down to the first one.
PostgreSQL also joined expressions with AND and lost the constraint names, so
`DomainCheckConstraint` and `Domain.getChecks()` were added to the shared Schema model and are used by both Dialects.
This is a change for Oracle 23ai/26ai; Domain generation for collection types on older Oracle is not changed.

Simple settings work as before:

```java
Domain domain = new Domain("POSITIVE").setDataType(DataType.INT).setCheck("VALUE > 0");
```

When named or multiple CHECKs are needed:

```java
Domain domain = new Domain("BOUNDED").setDataType(DataType.INT);
domain.getChecks().add(new DomainCheckConstraint("CK_LOWER", "VALUE > 0"));
domain.getChecks().add(new DomainCheckConstraint("CK_UPPER", "VALUE < 100"));
```

In Oracle, `setDeferrability` and `setEnable` can be given per constraint.
The Oracle-specific validation state and RELY are kept in `specifics.VALIDATED` (`VALIDATED`/`NOT VALIDATED`) and
`specifics.RELY` (`RELY`/`NORELY`) of each CHECK. These are separate from `valid`, which indicates compilation validity.
Deferred constraints are generated as `DEFERRABLE INITIALLY DEFERRED/IMMEDIATE`, and the traditional single check uses the same generation rule.
PostgreSQL Domain CHECKs are generated as enabled and not deferrable; disabling or deferral settings are errors.

Also fixed the change of an unbounded `NUMBER` to `NUMBER(0,0)` found by the regeneration tests.
When the catalog precision and scale of an Oracle Domain are NULL, they are stored in the shared model as NULL.
Only in this case, where the default of generic decimal generation would change the meaning, the Oracle Factory generates `NUMBER`,
and `NUMBER(*,scale)` when only the scale is given.

Combining `check` and `checks`, missing names or expressions, duplicate names, and passing the new collection to an unsupported Factory are
explicit errors. Quoted names that differ in case are kept as different names. Domain CHECKs on ENUM are also rejected.

No existing methods were removed and the reading format of existing XML did not change. Only when the new collection is used is
`<checks><domainCheckConstraint name="..." expression="..."/></checks>` added.
Reading XML that contains this new element needs a sqlapp version that supports it.
CHECKs read from Oracle/PostgreSQL are stored in `getChecks()` rather than `getCheck()`, so
code that uses metadata and refers to the expression directly must also handle the new collection.
Code that builds the traditional single check by hand keeps working.

The XML, clone, ownership, diff and type registration of the shared model are tested, and for Oracle/PostgreSQL
the bulk read → XML → DDL path and the query count are verified. Oracle uses one query for Domain bodies + CHECKs,
one query for annotations, and PostgreSQL one query; there is no additional SELECT per object.
Real-database tests were again not run. Complete modeling of multi-column, Flexible and Enumerated Domains, named NOT NULL,
alternate types and Domain references still remains.

Commands run (`--gradle-user-home .gradle-user-home` was given to each command):

```powershell
.\gradlew.bat :sqlapp-core:test --tests 'com.sqlapp.data.schemas.DomainChecksTest'
.\gradlew.bat :sqlapp-core-oracle:test --tests 'com.sqlapp.data.db.dialect.oracle.metadata.OracleDomainNamedChecksTest' :sqlapp-core-postgres:test --tests 'com.sqlapp.data.db.dialect.postgres.metadata.PostgresDomainNamedChecksTest'
.\gradlew.bat :sqlapp-core:test
.\gradlew.bat :sqlapp-core-oracle:test :sqlapp-core-postgres:test :sqlapp-core-h2:test :sqlapp-command:test --tests 'com.sqlapp.data.db.command.generator.*' --tests 'com.sqlapp.data.db.command.migration.assessment.*Oracle*' :sqlapp-gradle-plugin:test --tests 'com.sqlapp.gradle.plugins.*Oracle*'
```

The first compilation of the shared model needed required methods, and the broad tests needed the Factory registration and the expected type count for the new Schema type to be fixed.
`sqlapp-core:test` passed 1184 tests in the final state. The failure of the Oracle deferral test was resolved by fixing DEFERRABLE generation.
In the final result Oracle 122, PostgreSQL 299 and H2 48 tests also had 0 failures.
The Command generator and Oracle-related tests and the Oracle-related Gradle plugin tests also passed.
The only generated output came from running the tests; there are no intentional changes to generated files to commit.

Specification references: [Oracle CREATE DOMAIN](https://docs.oracle.com/en/database/oracle/oracle-database/26/sqlrf/create-domain.html),
[Oracle ALL_DOMAIN_CONSTRAINTS](https://docs.oracle.com/en/database/oracle/oracle-database/26/refrn/ALL_DOMAIN_CONSTRAINTS.html),
[PostgreSQL CREATE DOMAIN](https://www.postgresql.org/docs/18/sql-createdomain.html).

## Follow-up: multi-column Domains, references and Duality details

Added an optional `Domain.columns` and `DomainColumn` to the shared model.
The settings and XML of traditional scalar Domains are kept, and additional XML elements are output only when columns are set.
The Oracle 23ai/26ai CREATE Factory generates the following model in the form `AS (CITY AS ..., ZIP AS ...)`.
Unsupported Factories, columns without a type, duplicate column names, and combining a scalar type/default/nullability with columns are errors.

```java
Domain address = new Domain("ADDRESS");
address.getColumns().add(new DomainColumn("CITY").setDataType(DataType.VARCHAR).setLength(80));
address.getColumns().add(new DomainColumn("ZIP").setDataType(DataType.INT));
address.getChecks().add(new DomainCheckConstraint("CK_ZIP", "ZIP > 0"));
```

The dedicated Oracle26ai DomainReader reads the column definitions of ordinary Domains in bulk for the whole target set.
In addition to one read for bodies and CHECKs, one read for columns of multi-column Domains and one read for annotations, it reads complete DDL and dependencies with one query each.
The number of JDBC SELECTs is not proportional to the number of Domains. Inside the complete DDL query, DBMS_METADATA is evaluated per object.
Reading fails if fewer columns than expected are found. When 26ai has an alternate type, the component columns of the main type are kept as auxiliary information,
and the complete DDL including the alternate type is output again as the authoritative definition.
Queries that use the new `ALL_DOMAINS.TYPE` column are limited to 26ai.
23ai also reads multi-column Domains with the existing `COLS` and the column catalog, sharing the bulk column definition reading with 26ai.
On 23ai, bodies and CHECKs, column definitions of multi-column Domains and annotations are read with one query each.
The existing filter by COLUMN_NAME was removed, and object-level and column-level annotations are kept separately.
The catalog content of older release updates has not been verified on a real database; this does not add 26ai-specific columns to 23ai.
For what the structured model alone cannot reproduce completely, such as Flexible/Enumerated Domains, alternate types, NOT NULL constraints and object-level annotations of scalar Domains,
an executable definition is kept with `DBMS_METADATA.GET_DDL('SQL_DOMAIN', ...)`.
These `definition`s are authoritative, and the auxiliary columns/checks are not required.
SQL_DOMAIN is a compatible name that is also available in 26ai. Insufficient metadata privileges and DDL read failures are propagated.

References between Domains are read in bulk from `ALL_DEPENDENCIES`, and owner and name pairs are kept as JSON in specifics.
Reading and building the CREATE set put referenced Domains first, and cyclic references or invalid dependency information are errors.
Referenced Domains outside the read scope must already exist.
The Oracle 23ai/26ai Catalog CREATE uses the registered Schema Factories: after generating types, sequences and so on in each Schema,
it generates the Domains of all Schemas in dependency order and then generates the tables.
CREATE of a single Schema is as before, and the order of Schemas in the Catalog input and of the Domain collection is not changed.
When individual Schemas are generated separately, and for cross-Schema dependencies between objects other than Domains, the caller manages the order.
SQL identifiers inside a definition do not follow renames automatically.

`Column.setDomain` refers to a Domain of the shared Schema model. XML keeps `domainName`,
`domainSchemaName` where needed, and `domainColumnName` for multi-column Domains, and after reading they are resolved to the
same Domain in the Schema. Oracle columns with a type or length keep their physical type and generate a `DOMAIN` clause.
A single-column reference without a type uses the Domain itself as the type name.

To associate a multi-column Domain:

```java
table.getColumns().add(new Column("LOCATION").setDomain(address).setDomainColumnName("CITY"));
table.getColumns().add(new Column("POSTCODE").setDomain(address).setDomainColumnName("ZIP"));
// Generates DOMAIN ADDRESS(LOCATION, POSTCODE) in the Domain's column order.
```

When the same Domain is associated several times, give the columns of each group the same
`specifics.oracle.domain.associationId`. Metadata reading keeps Oracle's
`DOMAIN_ASSOCIATION_ID`. Missing associations and duplicates within the same group are errors.
Renaming a Domain or a referenced component is followed by the references, and clone resolves them to the target Schema.
Renaming inside SQL expressions such as CHECK is not part of this change.
PostgreSQL generates scalar Domain types from this shared reference. Unsupported generic SQL Builders reject the reference instead of silently dropping it.

For 26ai Duality Views, besides the overview, the table and column details are read with one bulk query each.
Parent/child table numbers, relationships, WHERE, flex, JSON keys, hidden/generated, PK/ETAG/ORDER positions and updatability are kept.
They can be retrieved with `OracleJsonDualityViewUtils.getTableDetails(view)` and `getColumnDetails(view)`.
The details are stored in the existing `specifics` as JSON catalog rows that keep their types, and are kept in XML too.
The authoritative DDL is the traditional View statement; no separate GraphQL body is synthesized from the detail rows.
Missing catalog privileges or a missing view are distinguished as warnings, while SQL errors and the like are propagated.

Verification covers XML, clone, diff and rename of the shared model, the association SQL of both Dialects, Oracle's
bulk read → XML → DDL, Duality details, and distinguishing privilege errors. No connection to a real database was made.
At the time of the shared change, all module unit tests passed: core 1187, Oracle 135, PostgreSQL 300 and H2 49.
After the change to 23ai multi-column reading and cross-Schema Domain order, all 139 Oracle tests were confirmed to pass.
The added target tests are `OracleMultiColumnDomainTest` and `OracleCatalogDomainOrderTest`.
They check cross-Schema creation order and cycle detection, XML round trip, keeping the input order, and the traditional order of a Catalog without Domains.
The modules changed this time are only sqlapp-core-oracle and the development documents. There are no breaking changes to existing public API, XML format or dependencies.
The added tests were rerun after fixing the ResultSet mock and the expected SQL whitespace on the first run.
The condition expression for annotation targets made compilation slow because of type inference, so the run was interrupted, changed to an explicit common type and rerun.
The added complete DDL tests were rerun after fixing expectations about the constructor and the list representation of definitions.

Main commands run (`--gradle-user-home .gradle-user-home` was given to each command):

```powershell
.\gradlew.bat :sqlapp-core:test --tests 'com.sqlapp.data.schemas.DomainColumnsTest' --tests 'com.sqlapp.data.schemas.ColumnDomainReferenceTest'
.\gradlew.bat :sqlapp-core-oracle:test --tests 'com.sqlapp.data.db.dialect.oracle.metadata.OracleMultiColumnDomainTest' --tests 'com.sqlapp.data.db.dialect.oracle.metadata.Oracle26aiDualityDetailsTest'
.\gradlew.bat :sqlapp-core:test :sqlapp-core-oracle:test :sqlapp-core-postgres:test :sqlapp-core-h2:test --continue
.\gradlew.bat :sqlapp-command:test --tests 'com.sqlapp.data.db.command.generator.*' --tests 'com.sqlapp.data.db.command.migration.assessment.*Oracle*' :sqlapp-gradle-plugin:test --tests 'com.sqlapp.gradle.plugins.*Oracle*'
```

A structured editing API for Flexible/Enumerated Domains, named NOT NULL and the annotation scope of single-column Domains
still remains, but saving and re-output through complete DDL on 26ai is supported.
Real-database compatibility with older 23ai release updates and verification by running all DDL on a real database remain.

Specification references:

- [Oracle multi-column Domains](https://docs.oracle.com/en/database/oracle/oracle-database/26/sqlrf/create-domain.html)
- [ALL_DOMAINS](https://docs.oracle.com/en/database/oracle/oracle-database/26/refrn/ALL_DOMAINS.html)
- [DBMS_METADATA](https://docs.oracle.com/en/database/oracle/oracle-database/26/arpls/DBMS_METADATA.html)
- [Domain dependencies](https://docs.oracle.com/en/error-help/db/oci-11502/index.html)
- [Duality tables](https://docs.oracle.com/en/database/oracle/oracle-database/26/refrn/ALL_JSON_DUALITY_VIEW_TABS.html)
- [Duality columns](https://docs.oracle.com/en/database/oracle/oracle-database/26/refrn/ALL_JSON_DUALITY_VIEW_TAB_COLS.html)

## 2026-10-16: additional check of Domain type information

Added COLLATION from the existing catalog to the scalar Domain query of Oracle 23ai/26ai,
and kept it through the Domain model, XML and the COLLATE clause of CREATE DOMAIN.
When an unsupported ENUM or array type is set on a component of a multi-column Domain, DDL that drops the type information is
not generated; instead an error that names the object directs the user to specify a complete definition.
The existing behavior of not requiring auxiliary components when complete DDL exists is kept.

The change is limited to the Oracle module; there is no change to public API, XML format or module dependencies.
The target tests are OracleDomainCheckTest and OracleMultiColumnDomainTest.
After the target tests passed, all 141 Oracle tests, 149 command generator/Oracle assessment tests and
1 Oracle-related Gradle plugin test passed with the Gradle Wrapper. core, PostgreSQL and H2 were not changed this time and were not rerun.
Multi-line DISPLAY/ORDER expressions keep their restriction, because line breaks are normalized in the XML attributes of the existing specifics.
In the first test of this check, the expectation of keeping line breaks failed; that change was withdrawn and the target tests were rerun.
No connection to a real database and no execution of generated DDL took place.

## 2026-10-16: Domains with complete DDL and table associations

Domains with alternate types also read the component columns of the main type in bulk, and keep the order of correspondence with table columns through XML.
The component column query is limited to DATA_TYPE_ID=1. The alternate type itself is kept as complete DDL and is not rebuilt from the auxiliary columns.
The temporary flag check after a successful DDL read now checks the actual value instead of whether the Map contains the key.
The added read → XML → Domain DDL/table DDL tests also fixed the misjudgment on this success path.

Table associations of Flexible Domains require support for USING with the discriminant.
For references whose component columns cannot be resolved, an error is returned instead of generating an invalid scalar form or DDL without USING.
The follow-up below added USING generation when component columns exist. Output of complete DDL for the Domain itself is kept.
The change is in the Oracle module; there is no change to public API, XML format or dependencies. Real-database tests were not run.
After the target tests passed, all 143 Oracle tests, 149 command generator/Oracle assessment tests and
1 Oracle-related Gradle plugin test passed with the Gradle Wrapper. The unchanged core, PostgreSQL and H2 were not rerun.

## 2026-10-16: USING for Flexible Domains

The Oracle26ai Reader reads the component columns of FLEXIBLE Domains with an additional bulk SELECT.
ALL_DOMAIN_COLS.DISCRIMINANT is kept in specifics.oracle.domain.discriminant of DomainColumn,
distinguishing ordinary component columns from discriminant columns within the same Domain.columns. Ordinary component columns and discriminant columns each keep catalog order.
The complete definition is authoritative for the Domain's selector expression, and the same DDL is not parsed for associations.
This information is kept in XML and clone, and mapped to table columns with the existing domainColumnName and associationId.

For example, the following association can be generated:

```sql
CREATE TABLE T (
    CATEGORY NUMBER,
    PAYLOAD VARCHAR2(80),
    DOMAIN APP.CHOICE(PAYLOAD) USING (CATEGORY)
);
```

In a manual model, set FLEXIBLE in OracleDomainAssociationUtils.KIND and true in
OracleDomainAssociationUtils.DISCRIMINANT of the discriminant DomainColumn. Each table column states its physical type explicitly.
Generation for Oracle23ai, unresolved component columns, missing correspondences and Flexible Domains without a discriminant column are errors.
CREATE of the Flexible Domain itself needs a complete definition. Structured editing of the selector expression is not supported.
References to Oracle26ai-specific catalog columns are limited to the 26ai Reader; there are no breaking changes to the common model, public API or XML format.
The target tests are OracleAdvancedDomainDefinitionTest and OracleDomainAssociationTest. Real-database tests were not run.
After the target tests passed, all 145 Oracle tests, 149 command generator/Oracle assessment tests and
1 Oracle-related Gradle plugin test passed with the Gradle Wrapper. The unchanged core, PostgreSQL and H2 were not rerun.

Specification references: [ALL_DOMAIN_COLS](https://docs.oracle.com/en/database/oracle/oracle-database/26/refrn/ALL_DOMAIN_COLS.html),
[Flexible Domain associations](https://docs.oracle.com/en/database/oracle/oracle-database/26/adfns/registering-application-data-usage-database.html).

## 2026-10-16: ALTER TABLE for single-column Domain references

Added an ALTER TABLE Factory for Oracle23ai/26ai. Removing a single-column Domain or switching to another Domain
generates a dedicated `MODIFY (column) DROP DOMAIN` before the existing column change processing.
Removing a Domain is not mixed into the same statement as other column changes, and changes to type, default, nullability and so on are delegated to the existing Factory.
If there is no physical type after removal, it is not guessed; it is an error.

```sql
ALTER TABLE APP.T MODIFY (V) DROP DOMAIN;
ALTER TABLE APP.T MODIFY (V VARCHAR2(40) DOMAIN APP.NEW_DOMAIN);
```

Constraints derived from the Domain follow Oracle's standard DROP DOMAIN handling. Specifying PRESERVE CONSTRAINTS was not added this time.
A diff that renames a Domain column and changes something else at the same time is rejected, to avoid data loss through the existing DROP/ADD processing.
For changes to associations of multi-column/Flexible Domains, the follow-up below added group-level ALTER generation.
The Factory registration for Oracle21c and earlier is kept, and the common model, XML and module dependencies are not changed.
The target test is OracleDomainAlterTableTest. The first run was rerun after fixing the expectation for quoted identifiers.
After the target tests passed, all 148 Oracle tests, 149 command generator/Oracle assessment tests and
1 Oracle-related Gradle plugin test passed with the Gradle Wrapper. The unchanged core, PostgreSQL and H2 were not rerun.
Real-database tests were not run.

Specification reference: [Removing Domain associations](https://docs.oracle.com/en/database/oracle/oracle-database/26/adfns/registering-application-data-usage-database.html).

## 2026-10-16: group ALTER for multi-column Domains

CREATE and ALTER share the resolution of association groups, the validation of component columns and the order of ordinary/discriminant columns.
ALTER compares the source and target groups, removes changed old groups, then delegates to column change processing,
and associates changed new groups last. The same order applies to adding and removing associated columns.
Incomplete groups, component columns without a counterpart and duplicate component columns are rejected before generation.

```sql
ALTER TABLE APP.T MODIFY (CX, CY) DROP DOMAIN;
-- required physical column changes
ALTER TABLE APP.T MODIFY (CX, CY) ADD DOMAIN APP.PAIR;
```

ALTER of a Flexible Domain lists the ordinary component columns first and the discriminant columns after them.
Following Oracle's official ALTER syntax, and unlike the USING clause of CREATE, the columns are listed in one MODIFY column list.
Flexible associations on Oracle23ai are rejected, and the existing safety check against combining rename with other changes is kept.
Constraints derived from the Domain follow Oracle's standard DROP DOMAIN handling.
Only the Oracle module and documents changed; the common model, XML format and dependencies are not changed.
The target tests are OracleDomainAlterTableTest and OracleDomainAssociationTest. Real-database tests were not run.
Adding and removing associated columns and the ordinary/discriminant column order of Flexible Domains were also verified.
All 149 Oracle tests, 149 command generator/Oracle assessment tests and
1 Oracle-related Gradle plugin test passed with the Gradle Wrapper. The unchanged core, PostgreSQL and H2 were not rerun.

Specification reference: [Changing associations of multi-column/Flexible Domains](https://docs.oracle.com/en/database/oracle/oracle-database/26/adfns/registering-application-data-usage-database.html).

## 2026-10-16: lifecycle, dependency order and read reproducibility in one change

The following paths were implemented and verified together.

- ADD, MODIFY and DROP of DISPLAY/ORDER on structured Domain bodies, and ADD, REPLACE and DROP of object annotations.
- An order in which referenced Domains come first in CREATE diffs of a Domain set, and referencing Domains come first in DROP sets and deletion diffs.
- In Schema/Catalog diffs, an order that drops Domains after referencing tables have been changed and their associations removed.
- When a manual model without product information or a clone falls back to the generic Dialect, using the explicitly selected Oracle23ai/26ai Registry.
- Keeping complete DDL when multi-line DISPLAY/ORDER expressions are detected on 26ai. Even if line breaks change in the XML attributes of specifics, regeneration uses the authoritative definition.
- Reflecting BYTE/CHAR settings of manual Domains and DomainColumns in CREATE. Character-type Domains read on 26ai keep complete DDL instead of guessing the original length semantics.

```sql
ALTER DOMAIN APP.D ADD DISPLAY TO_CHAR(VALUE);
ALTER DOMAIN APP.D MODIFY ORDER -VALUE;
ALTER DOMAIN APP.D ANNOTATIONS (REPLACE Label 'New label');
ALTER DOMAIN APP.D DROP DISPLAY;
```

Registered State.Modified of Domain/Schema/Catalog with the corresponding Factories.
Unsupported changes to Domain bodies, such as type, CHECK, name, Flexible selector expression and complete definition, are not replaced
with DROP/CREATE but are errors that name the object. Using structured ALTER requires a Domain model whose authoritative form is not a complete definition.
Deletion in a Catalog diff that includes another Schema referring to the Domain needs decorateSchemaName=true.
Domain dependency order in Catalog addition diffs is resolved in the next follow-up.
For combinations of individually generated Schemas and for cross-Schema dependencies other than Domains, the caller still manages the order.

26ai's ALL_DOMAIN_COLS has no clear identifying column equivalent to CHAR_USED, so the complete DDL of character-type Domains
is also read in the same bulk query. Insufficient DBMS_METADATA privileges are propagated as read failures.
Older 23ai metadata does not use this 26ai query. The restriction on manual multi-line DISPLAY/ORDER expressions is kept.

The changed modules are only sqlapp-core-oracle and the development documents. There are no breaking changes to the common model, XML format or module dependencies.
Added OracleSqlBuilder.domainTypeDefinition; the existing general type output API is not changed.
The target tests are OracleAlterDomainTest, OracleDomainDependenciesTest, OracleDomainMigrationOrderTest,
OracleAdvancedDomainDefinitionTest and OracleDomainCheckTest.
Fixed the first compilation failures caused by the inheritance and diff API specifications, fixed the fallback to the generic Dialect found by the Schema/Catalog integration tests, and reran.
In the final verification, all 157 Oracle tests, 149 command generator/Oracle assessment tests and 1 Oracle-related Gradle plugin test passed.
The test tasks of core 1187, PostgreSQL 300 and H2 49 also succeeded (these three modules were UP-TO-DATE and not rerun).
There were 0 failures or skips among the targets run this time. git diff --check also succeeded.
No connection to a real database, no real DDL execution and no intentional change to generated output took place.

Main verification commands (`--gradle-user-home .gradle-user-home` was given):

```powershell
.\gradlew.bat :sqlapp-core-oracle:test --tests '*OracleAlterDomainTest' --tests '*OracleDomainDependenciesTest' --tests '*OracleDomainMigrationOrderTest' --tests '*OracleAdvancedDomainDefinitionTest' --tests '*OracleDomainCheckTest'
.\gradlew.bat :sqlapp-core:test :sqlapp-core-oracle:test :sqlapp-core-postgres:test :sqlapp-core-h2:test :sqlapp-command:test --tests 'com.sqlapp.data.db.command.generator.*' --tests 'com.sqlapp.data.db.command.migration.assessment.*Oracle*' :sqlapp-gradle-plugin:test --tests 'com.sqlapp.gradle.plugins.*Oracle*' --continue
```

Specification references: [ALTER DOMAIN](https://docs.oracle.com/en/database/oracle/oracle-database/26/sqlrf/alter-domain.html),
[Annotations](https://docs.oracle.com/en/database/oracle/oracle-database/26/sqlrf/annotations_clause.html),
[ALL_DOMAIN_COLS](https://docs.oracle.com/en/database/oracle/oracle-database/26/refrn/ALL_DOMAIN_COLS.html).

## 2026-10-16: cross-Schema dependency order in Catalog addition diffs

Catalog ALTER on Oracle23ai/26ai orders added Domains and the SQL of their prerequisites and users by dependency.
Added sequences, types, packages and so on, and objects created at Catalog level, are treated as prerequisites, and the dependency information between Domains
is used to create referenced Domains first. Both ALTERs that set a Domain on an existing table and CREATE of new tables are handled.
The existing processing order of table changes, indexes, views and so on is kept, and the SQL of prerequisites and Domains is run first where needed.
The same order applies to Flexible Domains with ordinary and discriminant columns.

The representative example verified has this order:

```text
BASE.SEQ / BASE.X → BASE.D → APP.CHOICE → APP.T → indexes of APP.T → APP.TV
```

Not only changes to existing Schemas but also Catalog diffs that include new Schemas are covered.
The original Schema model and collection order are not changed. Catalog diffs that add or remove Domains need
decorateSchemaName=true, and unspecified Schemas are not guessed from the search path at run time.
Processing without Domains keeps the existing order. Cyclic dependencies are rejected with an error that names the objects.
References between added Domains use the existing specifics.oracle.domain.dependencies and are not guessed by parsing SQL from the complete DDL text.
Read models use the information read in bulk; when complete DDL is built by hand, the dependencies must also be specified.
Referenced objects outside the Catalog, required privileges such as EXECUTE, and cross-Schema references other than Domains remain the caller's responsibility.

In addition, the changed Schema/Catalog model is validated, and if Table column references to a deleted Domain or references between Domains
remain, generation rejects them. SQL that drops a dependency first and then fails on the real database is not returned.
Dependent objects on the real database that are not in the Catalog have not been verified.

The changed modules are only sqlapp-core-oracle and documents. The common model, XML format and public configuration format are not changed.
The target tests are OracleCatalogDomainAdditionOrderTest and OracleDomainMigrationOrderTest.
They check XML round trip, 23ai/26ai, existing tables, new Schemas, prerequisite objects, the order of indexes and views,
cycles, incomplete deletion, rejection of unqualified names and keeping the input collection order.
No connection to a real database or DDL execution took place.
After the target tests passed, all 164 Oracle tests, 149 command generator/Oracle assessment tests and
1 Oracle-related Gradle plugin test passed (0 failures or skips).
The unchanged core, PostgreSQL and H2 were not rerun this time. git diff --check also succeeded.

Main commands run (`--gradle-user-home .gradle-user-home` was given):

```powershell
.\gradlew.bat :sqlapp-core-oracle:test --tests '*OracleCatalogDomainAdditionOrderTest' --tests '*OracleDomainMigrationOrderTest'
.\gradlew.bat :sqlapp-core-oracle:test :sqlapp-command:test --tests 'com.sqlapp.data.db.command.generator.*' --tests 'com.sqlapp.data.db.command.migration.assessment.*Oracle*' :sqlapp-gradle-plugin:test --tests 'com.sqlapp.gradle.plugins.*Oracle*' --continue
```

## 2026-10-16: consistency of Domain metadata and character type inference

The scope is Oracle 23ai/26ai, and the only changed module is sqlapp-core-oracle.
Public API, the common model and XML format are not changed.

- The 26ai Flexible Domain bulk query returns the number of ordinary component columns read and
  ALL_DOMAINS.DISCRIMINANTCOLS, and the component column count after reading is checked against them.
  Missing or inconsistent columns are errors that name the Domain, and the number of SELECTs did not increase.
  The ordinary column count is based on the set of rows read, so detecting gaps in the catalog itself is not guaranteed.
- Component column annotations on 23ai/26ai resolve identifiers by exact match, and annotations on unknown columns are rejected.
- Column annotations that contain line breaks on 26ai keep complete DDL, so even if line breaks are normalized in an XML round trip,
  the CREATE statement reproduces the original value.
- When a physical character type is inferred from a Domain with complete DDL, BYTE/CHAR is not guessed.
  Specify characterSemantics of the Domain component column, or the physical type of the table column, explicitly.

OracleDomainMetadataIntegrityTest and OracleDomainAssociationTest verify missing component columns,
the case of identifiers, XML round trip of annotations, and rejection of character type inference versus explicit specification.
No connection to a real database or DDL execution took place. Saving complete DDL for annotations with line breaks on 23ai is not supported.
After the tests of the 4 target classes passed, all 168 Oracle tests, 149 command generator/Oracle assessment tests and
1 Oracle-related Gradle plugin test passed (0 failures, errors or skips).
core, PostgreSQL and H2 were not rerun this time. git diff --check also succeeded.
In the first test compilation, an overload with a null argument was ambiguous,
so the enum type in the test was made explicit.

Commands run (`--gradle-user-home .gradle-user-home` was given):

```powershell
.\gradlew.bat :sqlapp-core-oracle:test --tests '*OracleDomainMetadataIntegrityTest' --tests '*OracleAdvancedDomainDefinitionTest' --tests '*OracleDomainAssociationTest' --tests '*OracleDomainAnnotationIdentityTest'
.\gradlew.bat :sqlapp-core-oracle:test :sqlapp-command:test --tests 'com.sqlapp.data.db.command.generator.*' --tests 'com.sqlapp.data.db.command.migration.assessment.*Oracle*' :sqlapp-gradle-plugin:test --tests 'com.sqlapp.gradle.plugins.*Oracle*' --continue
```

## 2026-10-16: regenerating PACKAGE/TYPE and each BODY

OraclePackageReader/OraclePackageBodyReader no longer extract the body with regular expressions; they
store the header and body from the bulk ALL_SOURCE as complete CREATE OR REPLACE DDL in definition.
AUTHID, argument defaults, initialization blocks and named END are kept.
OracleTypeReader/OracleTypeBodyReader follow the same path, and for all four kinds, if the source cannot be read,
it is an error that names the owner and object. There is no additional SELECT per object.

The four corresponding CREATE Factories do not add a duplicate CREATE to complete DDL, and still accept the existing
definitions that start with PACKAGE/TYPE and generation from statement.
This change covers the inheritance range from the basic Oracle Dialect up to 26ai.
The only changed module is sqlapp-core-oracle; public API, XML format and dependencies are not changed.
The main regeneration information of read results becomes definition, so to change identifiers in a definition,
the DDL itself must also be updated. Structured TYPE columns are still kept as auxiliary metadata.

OraclePackageTypeRecreationTest verifies, for the basic version, 11gR2, 19c, 21c, 23ai and 26ai,
complete DDL and the traditional form of the four kinds, XML round trip, AUTHID/default arguments/named END, and missing source.
The existing OracleRoutineRecreationTest for functions and procedures also passed.
Reading and DDL execution on a real database have not been verified.
All 170 Oracle tests, 149 command generator/Oracle assessment tests and 1 Oracle-related Gradle plugin test
passed (0 failures, errors or skips). core, PostgreSQL and H2 were not rerun this time.
git diff --check also succeeded. There are no intentional changes to generated files.

Commands run (`--gradle-user-home .gradle-user-home` was given):

```powershell
.\gradlew.bat :sqlapp-core-oracle:test --tests '*OraclePackageTypeRecreationTest' --tests '*OracleRoutineRecreationTest'
.\gradlew.bat :sqlapp-core-oracle:test :sqlapp-command:test --tests 'com.sqlapp.data.db.command.generator.*' --tests 'com.sqlapp.data.db.command.migration.assessment.*Oracle*' :sqlapp-gradle-plugin:test --tests 'com.sqlapp.gradle.plugins.*Oracle*' --continue
```

## 2026-10-16: CREATE/REFRESH of Materialized Views

Removed the invalid OR REPLACE from the structured generation of OracleCreateMviewFactory, and
reflected in SQL the specifics.BUILD_MODE (IMMEDIATE/DEFERRED),
REFRESH_METHOD (FAST/COMPLETE/FORCE/NEVER) and REFRESH_MODE (COMMIT/DEMAND/NEVER) kept by the existing Reader.
When unset, Oracle's default behavior is kept.
NEVER is generated as NEVER REFRESH, and contradictory settings, invalid values and a missing query are rejected.
PREBUILT and ON STATEMENT cannot be fully reproduced from structured information alone because of additional prerequisites and options,
so they require a complete definition. Complete DDL is not rewritten, and the structured options are auxiliary information.

OracleRefreshMviewFactory generates
BEGIN DBMS_MVIEW.REFRESH(list => 'schema.name'); END; instead of the former ALTER MATERIALIZED VIEW ... REFRESH.
Identifier quoting, escaping of string literals and decorateSchemaName are applied.
The refresh method is omitted and the database's default method is used. A model with NEVER REFRESH is
not treated as succeeding with no operation; it is rejected at generation.

Only sqlapp-core-oracle and documents changed. There is no change to public API, configuration keys, models or XML format,
and no additional query. The common path from the basic Oracle Dialect to 26ai was fixed.
OracleMviewRecreationTest verifies XML round trip of read options, CREATE/REFRESH,
the basic version, 11gR2, 19c, 21c, 23ai and 26ai, quoted identifiers, invalid values, NEVER and complete DDL.
The first run failed because of the return type of inherited setters in the test and a missing ResultSet mock; after the fixes the 5 target tests passed.

Reading, DDL and refresh were not run on a real database. Detailed reproduction of physical storage, refresh schedules,
query rewrite, ROWID/PRIMARY KEY and similar is outside the scope of this change.
The per-object DDL query that remains in the DB link Reader also needs separate work.
All 175 Oracle tests, 149 command generator/Oracle assessment tests and 1 Oracle-related Gradle plugin test
passed (0 failures, errors or skips). core, PostgreSQL and H2 were not rerun this time.
The existing version boundaries of DialectResolver were checked and not changed.
git diff --check also succeeded. There are no intentional changes to generated files.

Commands run (`--gradle-user-home .gradle-user-home` was given):

```powershell
.\gradlew.bat :sqlapp-core-oracle:test --tests '*OracleMviewRecreationTest'
.\gradlew.bat :sqlapp-core-oracle:test :sqlapp-command:test --tests 'com.sqlapp.data.db.command.generator.*' --tests 'com.sqlapp.data.db.command.migration.assessment.*Oracle*' :sqlapp-gradle-plugin:test --tests 'com.sqlapp.gradle.plugins.*Oracle*' --continue
```

Specification references:

- [CREATE MATERIALIZED VIEW](https://docs.oracle.com/en/database/oracle/oracle-database/19/sqlrf/CREATE-MATERIALIZED-VIEW.html)
- [ALL_MVIEWS](https://docs.oracle.com/en/database/oracle/oracle-database/19/refrn/ALL_MVIEWS.html)
- [DBMS_MVIEW](https://docs.oracle.com/en/database/oracle/oracle-database/19/arpls/DBMS_MVIEW.html)

## 2026-10-16: remaining bulk reads, Materialized View reproducibility and annotation identifiers

Added DBMS_METADATA.GET_DDL('MATERIALIZED_VIEW',...) to the existing list query of Oracle10gMviewReader,
keeping the complete CREATE DDL in definition. The query in statement and the structured columns stay as auxiliary information.
PREBUILT precision settings, refresh schedules, query rewrite and so on can be regenerated from the DDL.
There is one JDBC SELECT regardless of the count, and GET_DDL is evaluated on the server for each row.
An empty DDL is an error that names the object, and GET_DDL privilege and read failures are also propagated.
Being able to see ALL_MVIEWS does not necessarily mean the DDL of other Schemas can be read; the
required DBMS_METADATA privileges are an additional prerequisite. The SQL for the old 8/9 series handled by the default Reader is not changed.
Identifiers and physical settings in the DDL do not follow model changes automatically and must be updated for the execution environment.

23ai/26ai register a dedicated Oracle23aiMviewReader and use the 23ai ColumnReader/IndexReader.
New catalog columns are not added to the old Reader, preventing missed auxiliary metadata such as VECTOR.
In a manual structured Mview model, quoted column aliases in column collection order are also reflected in CREATE.

Removed the per-object GET_DDL from OracleDbLinkReader/OraclePublicDbLinkReader.
Links whose ALL_DB_LINKS.USERNAME is NULL may not use a fixed user, and the
password or authentication method cannot be inferred from it. The name, owner, HOST, USERNAME and creation time of the existing list are kept,
and password stays unread. Recovering credentials of fixed users, distinguishing connected/current user, and a
new implementation of DB link CREATE/DROP are not included this time. The existing public Pattern constants are kept for compatibility.

Table/Column/Index annotations on 23ai/26ai match owner and identifier exactly.
APP and App, T and t, C and c, I and i are not confused. Rows that do not match are treated as out of scope,
and no additional SELECT is issued.

The only changed module is sqlapp-core-oracle. Public API, models, XML format and module dependencies are not changed.
OracleObjectMetadataBulkTest checks complete DDL/XML round trip of 25 Mviews, missing DDL, Reader version boundaries,
and query counts for private/public DB links that do not depend on the count.
OracleMviewRecreationTest checks column aliases, and OracleTableAnnotationIdentityTest checks quoted identifiers.
The target tests passed after fixing the tests for the allowed whitespace of column aliases and for the rule that the parent's Schema name takes priority for index Schema names.
No connection to a real database, no DB link connection and no execution of DDL or refresh took place.
All 182 Oracle tests, 149 command generator/Oracle assessment tests and 1 Oracle-related Gradle plugin test
passed (0 failures, errors or skips). core, PostgreSQL and H2 were not rerun this time.
git diff --check also succeeded. There are no intentional changes to generated files.

Commands run (`--gradle-user-home .gradle-user-home` was given):

```powershell
.\gradlew.bat :sqlapp-core-oracle:test --tests '*OracleObjectMetadataBulkTest' --tests '*OracleMviewRecreationTest'
.\gradlew.bat :sqlapp-core-oracle:test --tests '*OracleTableAnnotationIdentityTest'
.\gradlew.bat :sqlapp-core-oracle:test :sqlapp-command:test --tests 'com.sqlapp.data.db.command.generator.*' --tests 'com.sqlapp.data.db.command.migration.assessment.*Oracle*' :sqlapp-gradle-plugin:test --tests 'com.sqlapp.gradle.plugins.*Oracle*' --continue
```

Specification references:

- [DBMS_METADATA](https://docs.oracle.com/en/database/oracle/oracle-database/19/arpls/DBMS_METADATA.html)
- [ALL_DB_LINKS](https://docs.oracle.com/en/database/oracle/oracle-database/19/refrn/ALL_DB_LINKS.html)
- [Distributed Database Concepts](https://docs.oracle.com/en/database/oracle/oracle-database/19/admin/distributed-database-concepts.html)

## 2026-10-16: continuing when DBMS_METADATA privileges are missing

Split the complete Mview DDL read above into two bulk SELECTs: the ordinary list and DDL completion.
On 10g to 26ai, if DBMS_METADATA is allowed, definition is kept;
on ORA-01031 (insufficient privileges) or ORA-31603 (object not visible / cannot be read),
a warning is given and reading of statement, specifics and column information from the ordinary list continues.
ORA-31603 can also occur when the object has disappeared, so the warning treats it as insufficient privileges or an invisible object.
The DDL completion results of an Mview that hit a privilege error partway through are not applied, and the ordinary metadata is kept.
DDL completion is not run for an empty list, so there are at most two SELECTs, independent of the count.

The same warn-and-continue handling was applied to DBMS_METADATA completion of 26ai Domains.
Advanced Domains that could not be read are not guessed and added; the ordinary metadata already read is kept.
Domains whose complete DDL could not be read keep oracle.domain.definitionRequired,
and CREATE explicitly rejects them until a complete definition is specified.
Ordinary reading and regeneration when privileges are present are kept.
Other errors such as syntax or connection errors, and empty or missing DDL returned by a successful query, are not treated as warnings but propagated.

The scope is only sqlapp-core-oracle. No change to public API, XML format, configuration format or old Readers.
OracleMetadataPermissionTest verifies cause exception/SQLException chains, continuing with insufficient privileges,
propagation of ordinary errors and rejection of incomplete Domain regeneration.
OracleObjectMetadataBulkTest checks the two bulk reads with privileges and the XML round trip of complete DDL.
The first run failed because the test compared statement with a String; after changing it to List form the target tests passed.
No privilege changes, connection or DDL execution on a real database took place.
All 185 Oracle tests, 149 command tests and 1 Gradle plugin test passed
(0 failures, errors or skips). core, PostgreSQL and H2 were not rerun this time.
git diff --check also succeeded. There are no intentional changes to generated files.
The target tests OracleMetadataPermissionTest, OracleObjectMetadataBulkTest and
OracleAdvancedDomainDefinitionTest were run with Gradle's --tests, and then
the same whole-Oracle, command generator/Oracle assessment and plugin Oracle
test commands as in the previous section were run. All of them were given --gradle-user-home .gradle-user-home.

## 2026-10-16: privilege failure partway through DDL completion

Fixed the complete DDL completion of 26ai Domains to store results in a temporary collection and apply them
to the ordinary read model only after the completion SELECT succeeds. If a privilege error occurs partway through,
Flexible Domains and the like read up to that point are not added, and the Domains already read from the ordinary catalog are kept.
This prevents the path where a privilege error is continued with a warning and then reading incomplete Flexible component columns fails.
The existing Mview completion follows the same policy. There is no change to the SELECT count, public API or XML format.

Added the following to OracleMetadataPermissionTest:

- Even if Domain completion hits a privilege error after reading one row, no unfinished Flexible Domain is added.
- Even if Mview completion hits a privilege error after reading one row, the ordinary metadata of all objects is kept.
- If an object's DDL is missing without a privilege error, reading fails with an error that names the object.
- For an empty Mview list, the DDL completion SELECT is not run.

The only target module is sqlapp-core-oracle. The target tests and the existing advanced Domain and metadata consistency tests passed.
No privilege changes, connection or DDL execution on a real database took place.
All 188 Oracle tests, 149 command tests and 1 Gradle plugin test passed (0 failures, errors or skips).
core, PostgreSQL and H2 were not rerun this time. git diff --check also succeeded.
Commands run (all given --gradle-user-home .gradle-user-home):

```powershell
.\gradlew.bat :sqlapp-core-oracle:test --tests '*OracleMetadataPermissionTest' --tests '*OracleAdvancedDomainDefinitionTest' --tests '*OracleDomainMetadataIntegrityTest'
.\gradlew.bat :sqlapp-core-oracle:test :sqlapp-command:test --tests 'com.sqlapp.data.db.command.generator.*' --tests 'com.sqlapp.data.db.command.migration.assessment.*Oracle*' :sqlapp-gradle-plugin:test --tests 'com.sqlapp.gradle.plugins.*Oracle*' --continue
```

## 2026-10-16: auxiliary Mview settings without GET_DDL

OracleMviewReader keeps REWRITE_ENABLED, USE_NO_INDEX and
COMPILE_STATE from the existing ALL_MVIEWS list in specifics, and when COMPILE_STATE can be read it is also reflected in valid.
OracleCreateMviewFactory converts REWRITE_ENABLED=Y/N to ENABLE/DISABLE QUERY REWRITE and
USE_NO_INDEX=Y to USING NO INDEX. N keeps the default index behavior, and when unset no clause is added.
Values other than Y/N are rejected at generation. If there is a complete definition, that DDL takes priority as before.

These can be read from the ordinary catalog, so they also remain in the results of continuing with insufficient DBMS_METADATA privileges.
OracleMetadataPermissionTest checks CREATE regeneration after a privilege error, and OracleMviewRecreationTest checks
Y/N of both flags, XML round trip, compilation state and rejection of invalid values.
These columns also exist in the official Oracle9i catalog, and no new fixed catalog columns were added to the old Reader.
The SQL uses the existing A.*, and when a column is missing it is treated as unset by the existing setSpecifics check.
Only sqlapp-core-oracle and documents changed. Public API, XML format and SELECT count are not changed.
No reading, DDL or privilege changes on a real database took place.
All 189 Oracle tests, 149 command tests and 1 Gradle plugin test passed (0 failures, errors or skips).
core, PostgreSQL and H2 were not rerun this time. git diff --check also succeeded.
Commands run (all given --gradle-user-home .gradle-user-home):

```powershell
.\gradlew.bat :sqlapp-core-oracle:test --tests '*OracleMviewRecreationTest' --tests '*OracleMetadataPermissionTest' --tests '*OracleObjectMetadataBulkTest'
.\gradlew.bat :sqlapp-core-oracle:test :sqlapp-command:test --tests 'com.sqlapp.data.db.command.generator.*' --tests 'com.sqlapp.data.db.command.migration.assessment.*Oracle*' :sqlapp-gradle-plugin:test --tests 'com.sqlapp.gradle.plugins.*Oracle*' --continue
```

Specification references:

- [Oracle9i ALL_MVIEWS](https://docs.oracle.com/cd/B10500_01/server.920/a96536/ch286.htm)
- [Oracle19c ALL_MVIEWS](https://docs.oracle.com/en/database/oracle/oracle-database/19/refrn/ALL_MVIEWS.html)

## 2026-10-16: re-audit of tables, columns, constraints and indexes together

This change is limited to sqlapp-core-oracle and uses the shared Schema model and the existing SQL Factory paths.
No public API was removed, there is no change to XML/configuration formats, no added module dependency and no additional SELECT.
The existing boundaries of DialectResolver are kept, and newer syntax for generated columns checks the supported version at generation.

| Area | Gaps found and fixes |
| --- | --- |
| Foreign keys | The Schema/Table filter was also applied to the referenced side, dropping FKs to parents outside the scope. Referenced constraints are matched from ALL_CONSTRAINTS by owner and constraint name. The CTE is limited to the child's R constraints and the needed columns, and the unnecessary LONG SEARCH_CONDITION was also removed. |
| Constraint state | Deferral, enabled/disabled, VALIDATE/NOVALIDATE and RELY/NORELY of CHECK/UNIQUE/PK/FK are reflected in CREATE TABLE and ALTER TABLE ADD. Reading of the latter two was also added. |
| NOT NULL checks | Stopped excluding all of them, keeping named, disabled, unvalidated and deferred checks. Only ordinary enabled, validated, non-deferrable system-generated NOT NULL is left to column nullability. |
| NUMBER | A JDBC NULL precision is kept instead of being converted to 0. NUMBER and NUMBER(*,scale) are reproduced in column CREATE too. |
| Virtual columns | DATA_DEFAULT of VIRTUAL_COLUMN from 11g on is stored in formula, and GENERATED ALWAYS AS (...) VIRTUAL is generated instead of DEFAULT. |
| IDENTITY | From 12c on, regenerates ALWAYS/BY DEFAULT/BY DEFAULT ON NULL and the start, increment, range, cycle, cache and order settings of the shared Sequence. |
| DEFAULT ON NULL | Added reading and generation for ordinary columns from 12c on. |
| Tables | Keeps and generates the tablespace, temporary tables and the row retention of SYS$SESSION/SYS$TRANSACTION. A NULL compression state is not treated as enabled, and COMPRESS_FOR is converted to a valid compression clause. |
| Indexes | The index name of CREATE INDEX is also Schema-qualified according to decorateSchemaName. This prevents qualifying only the table name and creating the index in the connected Schema. |

For temporary tables in a manual model, specify Table.TableType.Temporary. Row retention is the optional
specifics.oracle.table.duration=SYS$SESSION or SYS$TRANSACTION; when unspecified,
Oracle's default ON COMMIT DELETE ROWS is used. Permanent tablespaces or compression on temporary tables,
invalid retention, invalid compression or constraint states, and unsupported ON UPDATE/ON DELETE actions are explicitly rejected.
Virtual columns before 11g and IDENTITY/DEFAULT ON NULL before 12c are also rejected.

CREATE and ALTER TABLE ADD of generated columns are supported, but structured changes to existing IDENTITY/virtual columns
are rejected except for a simple rename. CREATE clauses are not reused for unsupported MODIFY, and attributes are not silently dropped.
Named NOT NULL is kept as an auxiliary CheckConstraint, so it becomes a named CHECK when regenerated.

OracleSchemaParityRegressionTest verifies metadata reading, XML round trip, CREATE/ALTER ADD,
the basic version, 11gR2, 19c, 23ai and 26ai, the version boundaries of generated columns, the FK query structure when the parent is outside the scope,
one query per constraint Reader, quoted Schema/index names, NULL types, and compression and temporary tables.
The FK SQL was verified by source structure and read model; it is not a verification of running the query on Oracle.
The first test run failed because of case/statistics retrieval in the ResultSet mock, IF NOT EXISTS,
and the expectation for the implicit NOT NULL of IDENTITY; after the fixes the target tests passed.

What remains: running read → XML → DDL on a real database, old RU differences, invisible columns and advanced column attributes,
ALTER of existing generated columns, IOT/external tables/LOB storage, advanced index compression, expressions and operational states, and so on.
This verification alone does not establish parity for all table and index options.
No connection to a real database, DDL execution or production data change took place.
Manual DECIMAL/NUMERIC columns without a precision are also generated as Oracle NUMBER.
The caller must check that the version, edition and storage requirements of the compression method match the target Oracle.
Oracle UNIQUE/PK cannot have descending columns, so they are rejected. Combining IDENTITY with an independent DEFAULT expression is also rejected.

In the final implementation, all 199 Oracle tests, 149 command generator/Oracle assessment tests and 1 Gradle plugin test passed.
After that, all 10 OracleSchemaParityRegressionTest cases, including a final test assertion added for the same implementation, also passed.
There were 0 failures or skips in the final run. core, PostgreSQL and H2 were not rerun this time.
git diff --check also succeeded. There are no intentional changes to generated files.

Commands run (all given --gradle-user-home .gradle-user-home):

```powershell
.\gradlew.bat :sqlapp-core-oracle:test --tests '*OracleSchemaParityRegressionTest' --tests '*OracleIndexPlacementRegressionTest'
.\gradlew.bat :sqlapp-core-oracle:test --tests '*OracleSchemaParityRegressionTest' --tests '*OracleColumnDomainReferenceTest'
.\gradlew.bat :sqlapp-core-oracle:test --tests '*OracleSchemaParityRegressionTest' --tests '*OracleDomainAlterTableTest'
.\gradlew.bat :sqlapp-core-oracle:test :sqlapp-command:test --tests 'com.sqlapp.data.db.command.generator.*' --tests 'com.sqlapp.data.db.command.migration.assessment.*Oracle*' :sqlapp-gradle-plugin:test --tests 'com.sqlapp.gradle.plugins.*Oracle*' --continue
.\gradlew.bat :sqlapp-core-oracle:test --tests '*OracleSchemaParityRegressionTest'
```

Specification references:

- [Oracle constraint](https://docs.oracle.com/en/database/oracle/oracle-database/19/sqlrf/constraint.html)
- [Oracle Data Types](https://docs.oracle.com/en/database/oracle/oracle-database/19/sqlrf/Data-Types.html)
- [ALL_TABLES](https://docs.oracle.com/en/database/oracle/oracle-database/19/refrn/ALL_TABLES.html)
- [CREATE TABLE](https://docs.oracle.com/en/database/oracle/oracle-database/21/sqlrf/CREATE-TABLE.html)

## 2026-10-16: invisible columns, ALTER of the IDENTITY generation mode and a common LOB tablespace

From 12c on, the ordinary column query reads invisible columns with HIDDEN_COLUMN=YES and USER_GENERATED=YES
together with ordinary user columns. This is kept separate from the dedicated reading of system hidden columns, and invisible columns
store specifics.oracle.column.invisible=true. The shared hidden attribute is kept for system hidden columns.
Column reading stabilizes the order with INTERNAL_COLUMN_ID in addition to COLUMN_ID. The SQL for 11g and earlier is not changed.

CREATE/ADD generates INVISIBLE exactly once for ordinary, IDENTITY and virtual columns.
An explicit false becomes VISIBLE, and invalid values and settings for versions before 12c are rejected.
ALTER generates a change of VISIBLE/INVISIBLE alone as a single MODIFY clause.
When the type, name, default and so on change at the same time, a separate operation is required and attributes are not dropped.

For existing IDENTITY columns, switching between ALWAYS/BY DEFAULT/BY DEFAULT ON NULL can be generated with ALTER.
The type, Sequence, start value and so on are not changed, and START WITH or DROP/CREATE is not generated.
If the Sequence or physical column attributes also change, or the generation mode is invalid, it is explicitly rejected.
Changes to the expression of virtual columns and to the start value/increment of IDENTITY are still not supported.

The LOB tablespace uses the existing Table.lobTableSpaceName. An aggregation of ALL_LOBS per owner and table is JOINed
to the ordinary table list, and the tablespace is stored only when the tablespaces of all LOBs are non-NULL and unique.
The SQL stays one list SELECT, with no additional SELECT per LOB.
Per-column or partitioned LOB placement is not guessed and collapsed into a single value.
CREATE generates LOB (...) STORE AS (TABLESPACE ...) in the order of BLOB/CLOB/NCLOB columns.
Specifying it without LOB columns, and a permanent LOB tablespace on a temporary table, are rejected.

The only changed module is sqlapp-core-oracle. Public API, the common model, XML format and dependencies are not changed.
OracleColumnVisibilityTest verifies distinguishing ordinary/invisible/system hidden columns, XML round trip, version boundaries,
ALTER of visibility in both directions, switching the IDENTITY generation mode in both directions, not resetting the start value,
and reading, generation and invalid settings of the common LOB tablespace.
The first visibility ALTER test passed after fixing the expected whitespace inside parentheses.

IOTs need a model that keeps the correspondence of parent, overflow and mapping tables and the PK index, and LOB details need a model that keeps
SecureFile/BasicFile, compression, cache and so on per column/partition; this single LOB tablespace change does not
solve them. The shared Table is not a type that keeps a complete definition either, so the workaround of pushing complete DDL into specifics
was not done. Structured support for these and verification by rerunning on a real database remain.
No connection, DDL execution or privilege change on a real database took place.
All 205 Oracle tests, 149 command tests and 1 Gradle plugin test passed (0 failures, errors or skips).
core, PostgreSQL and H2 were not rerun this time. git diff --check also succeeded.
There are no intentional changes to generated files.

Commands run (all given --gradle-user-home .gradle-user-home):

```powershell
.\gradlew.bat :sqlapp-core-oracle:test --tests '*OracleColumnVisibilityTest' --tests '*OracleSchemaParityRegressionTest'
.\gradlew.bat :sqlapp-core-oracle:test :sqlapp-command:test --tests 'com.sqlapp.data.db.command.generator.*' --tests 'com.sqlapp.data.db.command.migration.assessment.*Oracle*' :sqlapp-gradle-plugin:test --tests 'com.sqlapp.gradle.plugins.*Oracle*' --continue
.\gradlew.bat :sqlapp-core-oracle:test
```

Specification references:

- [Managing Tables](https://docs.oracle.com/en/database/oracle/oracle-database/19/admin/managing-tables.html)
- [ALTER TABLE](https://docs.oracle.com/en/database/oracle/oracle-database/19/sqlrf/ALTER-TABLE.html)
- [ALL_LOBS](https://docs.oracle.com/en/database/oracle/oracle-database/19/refrn/ALL_LOBS.html)
- [LOB Storage](https://docs.oracle.com/en/database/oracle/oracle-database/19/adlob/managing-LOBs.html)

## 2026-10-16: ALTER of IDENTITY options and XML attribute order

For existing IDENTITY columns on Oracle 12c and later, changes not only to the generation mode but also to INCREMENT BY, MINVALUE/MAXVALUE,
CYCLE/NOCYCLE, CACHE/NOCACHE and ORDER/NOORDER are reflected in ALTER TABLE MODIFY.
Only the changed items are output, and the internal Sequence is not changed directly with ALTER SEQUENCE.
Changes to START WITH, the current value, the Sequence identifier or unsupported attributes, and simultaneous changes with the column type and so on, are rejected.
In Oracle, changing START WITH makes the other options use their defaults, so resetting the start position is
not automated and stays unsupported. Explicit removal of MIN/MAX becomes NOMINVALUE/NOMAXVALUE, and
cache=0 or cache=false becomes NOCACHE. An increment of 0, cache=1 or negative, an invalid minimum/maximum, and
settings where the increment or cache size after the change is ambiguous are rejected.

During verification it was found that setIdentityOrder/Cycle/Cache of the shared AbstractColumn discarded the value while
identity=false, so ORDER was lost depending on the order in which XML attributes were applied.
As with the numeric IDENTITY setters, the Sequence is created as needed and the value is kept even before the flag is set.
The identity flag itself is not changed. No Oracle-specific branch was added to core.
The XML format, public methods, defaults and module dependencies are kept.
The changed modules are sqlapp-core and sqlapp-core-oracle, and the users of the shared setters are all Dialects.

IdentityColumnOptionsTest checks setter order, XML round trip and independence of clones.
OracleIdentityOptionsTest verifies diff SQL after XML round trip, output of only the changed items, not outputting the start value,
and rejection of boundaries, ambiguous settings and restart. The first ORDER diff test failed,
and it passed after isolating the lost XML attribute and fixing the shared setters.
No connection to a real database, issuing of IDENTITY values or DDL execution took place.
After the target tests passed, core 1189, PostgreSQL 300, H2 49, Oracle 208,
149 command tests and 1 Gradle plugin test passed (0 failures, errors or skips).
git diff --check also succeeded. There are no intentional changes to generated files.

Commands run (all given --gradle-user-home .gradle-user-home):

```powershell
.\gradlew.bat :sqlapp-core:test --tests '*IdentityColumnOptionsTest' :sqlapp-core-oracle:test --tests '*OracleIdentityOptionsTest' --tests '*OracleColumnVisibilityTest' --tests '*OracleSchemaParityRegressionTest'
.\gradlew.bat :sqlapp-core:test :sqlapp-core-postgres:test :sqlapp-core-h2:test :sqlapp-core-oracle:test :sqlapp-command:test --tests 'com.sqlapp.data.db.command.generator.*' --tests 'com.sqlapp.data.db.command.migration.assessment.*Oracle*' :sqlapp-gradle-plugin:test --tests 'com.sqlapp.gradle.plugins.*Oracle*' --continue
```

Specification references:

- [ALTER TABLE identity_options](https://docs.oracle.com/en/database/oracle/oracle-database/19/sqlrf/ALTER-TABLE.html)

## 2026-10-16: ALTER of virtual column expressions and comment diffs

For existing virtual columns from 11g on, a change to formula alone is generated as ALTER TABLE MODIFY
(column GENERATED ALWAYS AS (...) VIRTUAL). DROP/ADD and re-specifying the type or DEFAULT are not done.
Changing the type, name and so on at the same time, blank expressions, and combination with persisted/identity are rejected.
For tables that have indexes or constraints in the model, an error asks for the dependency changes to be done first as a separate operation.
Dependencies on the real database outside the scope, and whether the expression is valid on Oracle, cannot be verified at generation.

Column changes to comments alone generate COMMENT ON instead of going to MODIFY.
In OracleAlterTableFactory, fixed the problem that comment processing was not reached without a physical storage diff,
the problem of casting the String value of a remarks diff to Column, and the problem that removal produced IS IS NULL.
This covers adding and removing comments on ordinary, virtual and IDENTITY columns and on the Table, and values that contain quotes.
Changing the expression and the comment at the same time requires separate operations.

The only changed module is sqlapp-core-oracle. There is no change to public API, XML format, dependencies or SELECT count.
OracleGeneratedColumnAlterTest verifies XML round trip of the expression, MODIFY generation, not dropping,
rejection of dependencies and simultaneous changes, and adding and removing comments on the three kinds of columns and the Table.
The first comment test found the existing cast defect, and after the fix the target tests passed.
No connection or DDL execution on a real database took place.
All 211 Oracle tests, 149 command tests and 1 Gradle plugin test passed (0 failures, errors or skips).
core, PostgreSQL and H2 were not rerun this time. git diff --check also succeeded.
There are no intentional changes to generated files.

Commands run (all given --gradle-user-home .gradle-user-home):

```powershell
.\gradlew.bat :sqlapp-core-oracle:test --tests '*OracleGeneratedColumnAlterTest' --tests '*OracleIdentityOptionsTest' --tests '*OracleColumnVisibilityTest'
.\gradlew.bat :sqlapp-core-oracle:test :sqlapp-command:test --tests 'com.sqlapp.data.db.command.generator.*' --tests 'com.sqlapp.data.db.command.migration.assessment.*Oracle*' :sqlapp-gradle-plugin:test --tests 'com.sqlapp.gradle.plugins.*Oracle*' --continue
```

Specification references:

- [Managing Tables](https://docs.oracle.com/en/database/oracle/oracle-database/19/admin/managing-tables.html)
- [ALTER TABLE](https://docs.oracle.com/en/database/oracle/oracle-database/19/sqlrf/ALTER-TABLE.html)
- [modify_virtcol_properties](https://docs.oracle.com/en/database/oracle/oracle-database/12.2/sqlqr/Subclauses.html)

## 2026-10-16: regenerating simple IOTs and index compression

sqlapp-core-oracle regenerates simple index-organized tables as ORGANIZATION INDEX.
ALL_TABLES and ALL_INDEXES are read in bulk to keep the IOT tablespace, and the internal overflow/mapping tables and the
IOT - TOP index are not generated as independent objects. Configurations without a primary key, disabled or deferrable primary keys, and
combinations with overflow/mapping, partitioning, compression or temporary are explicitly rejected.
This applies to the existing readers from Oracle 10g on, with no additional SELECT round trip.

ENABLED index compression with PREFIX_LENGTH, and ADVANCED LOW/HIGH, are kept in the common compressionType and
specifics. CREATE INDEX generates COMPRESS n or COMPRESS ADVANCED LOW/HIGH.
LOW is limited to 12c and later, and HIGH to 18c and later in this project's version classification
(HIGH is rejected for 12c because there is no dedicated 12.2 Dialect). Invalid prefix lengths and combinations with bitmap are also rejected.
Detailed compression per partition/subpartition and the lifecycle of index states are still not supported.

No change to public API, XML format or dependencies. OracleIotIndexRecreationTest verifies metadata → Table XML → DDL,
version boundaries and rejection of unsupported configurations. No real-database connection or DDL execution took place.
The 6 target tests, all 215 Oracle tests, 149 command tests and 1 Gradle plugin test passed
(0 failures, errors or skips). core, PostgreSQL and H2 were not rerun this time.
git diff --check also succeeded, and there are no intentional changes to generated files.

Commands run (all given --gradle-user-home .gradle-user-home):

```powershell
.\gradlew.bat :sqlapp-core-oracle:test --tests '*OracleIotIndexRecreationTest' --tests '*OracleIndexPlacementRegressionTest'
.\gradlew.bat :sqlapp-core-oracle:test :sqlapp-command:test --tests 'com.sqlapp.data.db.command.generator.*' --tests 'com.sqlapp.data.db.command.migration.assessment.*Oracle*' :sqlapp-gradle-plugin:test --tests 'com.sqlapp.gradle.plugins.*Oracle*' --continue
```

Specification references:

- [ALL_TABLES](https://docs.oracle.com/en/database/oracle/oracle-database/12.2/refrn/ALL_TABLES.html)
- [Managing Indexes](https://docs.oracle.com/en/database/oracle/oracle-database/23/admin/managing-indexes.html)

## 2026-10-16: regenerating index visibility and usability

sqlapp-core-oracle keeps ALL_INDEXES.STATUS in oracle.index.status and reflects UNUSABLE of ordinary non-partitioned indexes
in CREATE INDEX. It is treated as information separate from constraint enable.
From 11g on, a dedicated Oracle11gIndexReader keeps VISIBILITY in oracle.index.visibility and
generates VISIBLE/INVISIBLE at CREATE. Updated the reader selection for Table and Mview and the 23ai reader inheritance.
Readers for 10g and earlier do not refer to VISIBILITY. The existing bulk SELECT is used, and the SELECT count does not increase.

Invalid visibility/status, visibility on old Dialects and UNUSABLE on partitioned indexes are rejected.
Non-standard states of Vector indexes are also rejected instead of ignored. ALTER/REBUILD of existing indexes, per-partition states,
and additional state management such as FUNCIDX_STATUS of function indexes are not supported. The public configuration format and dependencies are not changed,
and the XML representation of the existing specifics is used. The added reader and protected hook are only additions to the existing API.
No real-database connection or DDL execution took place.

OracleIndexStateTest verifies XML → DDL, not referring to the column on old versions, reader selection,
and rejection of unsupported values and configurations. The first test found a failure caused by an incomplete partition model,
and after fixing the test model the 12 target tests passed.
All 220 Oracle tests, 149 command tests and 1 Gradle plugin test passed
(0 failures, errors or skips). core, PostgreSQL and H2 were not rerun this time.
There are no intentional changes to generated files, and git diff --check also succeeded.

Commands run (all given --gradle-user-home .gradle-user-home):

```powershell
.\gradlew.bat :sqlapp-core-oracle:test --tests '*OracleIndexStateTest' --tests '*OracleIotIndexRecreationTest' --tests '*Oracle23aiIndexReaderTest'
.\gradlew.bat :sqlapp-core-oracle:test :sqlapp-command:test --tests 'com.sqlapp.data.db.command.generator.*' --tests 'com.sqlapp.data.db.command.migration.assessment.*Oracle*' :sqlapp-gradle-plugin:test --tests 'com.sqlapp.gradle.plugins.*Oracle*' --continue
```

Specification references:

- [11g Managing Indexes](https://docs.oracle.com/cd/E11882_01/server.112/e25494/indexes.htm)
- [ALL_INDEXES](https://docs.oracle.com/en/database/oracle/oracle-database/19/refrn/ALL_INDEXES.html)
- [CREATE INDEX](https://docs.oracle.com/en/database/oracle/oracle-database/12.2/sqlrf/CREATE-INDEX.html)

## 2026-10-16: compression and inheritance of index partitions

sqlapp-core-oracle keeps ENABLED, ADVANCED LOW/HIGH and DISABLED from the existing bulk reads of
ALL_IND_PARTITIONS/ALL_IND_SUBPARTITIONS. null is not mistaken for enabled compression.
Enabled compression methods use the common compressionType, and an explicit DISABLED is also kept in the
oracle.index.compression specific so that it is not lost in an XML round trip. The common XML format and dependencies are not changed.

COMPRESS, COMPRESS ADVANCED LOW/HIGH and NOCOMPRESS are generated for partitions of Local and global range indexes.
The prefix length uses the setting of the index itself, and using prefix compression on a partition requires prefix
compression on the index itself. No compression clause is generated directly on subpartitions; inheritance from the partition is verified.
Individual changes to Hash partitions are rejected, and the same setting is inherited. The version limits of ADVANCED are
the same as for ordinary indexes: LOW from 12c on, HIGH from 18c on. Invalid values, compression of bitmap indexes and inheritance contradictions are rejected.

Also fixed an unnecessary equals sign in TABLESPACE in global partition generation, and missing
parentheses in VALUES LESS THAN (MAXVALUE). The fix also applies to the same syntax for tables that use the common Oracle partition factory.
Global composite index specifications are explicitly rejected. The only changed module is sqlapp-core-oracle, and
the only public API change is an added protected metadata hook. There is no additional SELECT, real-database access or DDL execution.

OracleIndexPartitionCompressionTest verifies metadata → XML → DDL, overriding with disabled compression,
subpartition inheritance, version boundaries, the hash restriction and the global bound syntax.
The first test found DISABLED being lost in the XML round trip, and after the fix the 13 target tests passed.
In the first run of all Oracle tests, 3 tests that expected the old syntax failed, so the corresponding handwritten SQL fixtures were
updated to the correct syntax, and the 20 ALTER and compression target tests passed.
In the end, all 227 Oracle tests, 149 command tests and 1 Gradle plugin test passed
(0 failures, errors or skips). In the last rerun, command/plugin had no changes and were UP-TO-DATE,
using the result of the previous run. core, PostgreSQL and H2 were not rerun this time.
git diff --check also succeeded. There are no intentional changes to generated files.
Index ALTER/REBUILD, per-partition state management and additional advanced physical attributes are still not supported.

Commands run (all given --gradle-user-home .gradle-user-home):

```powershell
.\gradlew.bat :sqlapp-core-oracle:compileJava
.\gradlew.bat :sqlapp-core-oracle:test --tests '*OracleIndexPartitionCompressionTest' --tests '*OracleIndexPlacementRegressionTest' --tests '*OracleIotIndexRecreationTest'
.\gradlew.bat :sqlapp-core-oracle:test --tests '*OracleAlterTableFactoryTest' --tests '*OracleIndexPartitionCompressionTest'
.\gradlew.bat :sqlapp-core-oracle:test :sqlapp-command:test --tests 'com.sqlapp.data.db.command.generator.*' --tests 'com.sqlapp.data.db.command.migration.assessment.*Oracle*' :sqlapp-gradle-plugin:test --tests 'com.sqlapp.gradle.plugins.*Oracle*' --continue
```

Specification references:

- [Using Key Compression with Partitioned Indexes](https://docs.oracle.com/database/121/VLDBG/GUID-0C13E8A8-568B-4A60-8A46-F1120D193EFE.htm)
- [ALL_IND_PARTITIONS](https://docs.oracle.com/en/database/oracle/oracle-database/26/refrn/ALL_IND_PARTITIONS.html)
- [ALL_IND_SUBPARTITIONS](https://docs.oracle.com/en/database/oracle/oracle-database/19/refrn/ALL_IND_SUBPARTITIONS.html)
- [CREATE INDEX](https://docs.oracle.com/en/database/oracle/oracle-database/19/sqlrf/CREATE-INDEX.html)

## 2026-10-16: state ALTER and REBUILD of existing indexes

sqlapp-core-oracle registered ALTER/REBUILD factories for Index.
In Table diffs too, a change to only the visibility or usability of an existing index generates ALTER INDEX instead of DROP/CREATE.
Supports VISIBLE/INVISIBLE changes from 11g on, changes from VALID (or unspecified) to UNUSABLE,
and REBUILD from UNUSABLE to an explicit VALID. When visibility and state change at the same time,
they are split into separate SQL statements. Visibility after REBUILD can also be changed explicitly.
States that do not exist in the Schema model are not guessed, so removing the target state and invalid transitions are rejected.

Ordinary BTree, bitmap and function indexes are covered, and simultaneous changes to structure or other specifics are rejected.
The overall visibility of a partitioned index can be changed, but overall REBUILD or state changes are rejected.
REBUILD of indexes on temporary tables and state operations on special indexes (Domain/Vector/Clustered and so on) are also rejected.
Explicit REBUILD uses the existing registry.createSql(index, SqlType.REBUILD),
and ALTER uses createDiffSql(original.diff(target)). Operations that specify a direct ALTER alone are rejected.
REBUILD is also registered in the traditional 10g registry, keeping the 11g visibility restriction. No resolver change.

New public factories are added, but there is no change to existing API, configuration formats or dependencies.
Index structure changes in a Table that do not include state changes keep the existing diff path.
There is no change to the SELECT count, and no real-database connection or DDL execution took place.
ALTER/REBUILD per partition/subpartition, ONLINE, tablespace moves, compression changes and rename are still not supported.

OracleIndexLifecycleTest verifies going through Table diffs, XML round trip, quoted schema/index names,
state recovery and separate SQL generation, registration on old and new Dialects, and rejection and no-op of unsupported operations.
The first run failed on the handling of diffs with flattened specifics and the construction of the test model; after the fixes the target tests passed.
The 21 target tests, all 235 Oracle tests, 149 command tests and 1 Gradle plugin test passed
(0 failures, errors or skips). core, PostgreSQL and H2 were not rerun this time.
git diff --check also succeeded. There are no intentional changes to generated files.

Commands run (all given --gradle-user-home .gradle-user-home):

```powershell
.\gradlew.bat :sqlapp-core-oracle:compileJava
.\gradlew.bat :sqlapp-core-oracle:test --tests '*OracleIndexLifecycleTest'
.\gradlew.bat :sqlapp-core-oracle:test --tests '*OracleIndexLifecycleTest' --tests '*OracleAlterTableFactoryTest'
.\gradlew.bat :sqlapp-core-oracle:test :sqlapp-command:test --tests 'com.sqlapp.data.db.command.generator.*' --tests 'com.sqlapp.data.db.command.migration.assessment.*Oracle*' :sqlapp-gradle-plugin:test --tests 'com.sqlapp.gradle.plugins.*Oracle*' --continue
```

Specification references:

- [ALTER INDEX](https://docs.oracle.com/en/database/oracle/oracle-database/19/sqlrf/ALTER-INDEX.html)
- [Managing Indexes](https://docs.oracle.com/en/database/oracle/oracle-database/19/admin/managing-indexes.html)
- [Oracle 10g ALTER INDEX](https://docs.oracle.com/cd/B13789_01/server.101/b10759/statements_1008.htm)

## 2026-10-16: state and recovery of index partitions/subpartitions

sqlapp-core-oracle keeps STATUS from the existing bulk reads of ALL_IND_PARTITIONS/ALL_IND_SUBPARTITIONS
in oracle.index.status of each partition/subpartition.
It is available in the existing readers from 10g on, with no additional SELECT. The XML format and dependencies are not changed.
It is kept separate from VALID of the ordinary index itself, and USABLE/UNUSABLE is used for the state of physical segments.

In Table diffs or the Index ALTER factory, USABLE (or unspecified) → UNUSABLE generates
ALTER INDEX MODIFY PARTITION/SUBPARTITION name UNUSABLE, and
UNUSABLE → USABLE generates ALTER INDEX REBUILD PARTITION/SUBPARTITION name.
Names are quoted by the existing builder, and the schema decoration option is also applied.
Simple partitions of Local/global indexes and subpartitions of Local composite indexes are handled.
Changing structure, tablespace, compression or other attributes at the same time, removing the state value and invalid transitions are rejected.
The parent partitions of a composite index are not physical segments, so state changes on the parent are rejected and subpartition operations are required.
REBUILD on temporary tables and state operations on special indexes are rejected as before.

UNUSABLE of each physical segment is also reflected in CREATE INDEX.
USABLE is the default state, and N/A of composite parents is not output in DDL. Regeneration and diff generation use the same state representation.
The only public API change is an added protected metadata hook, and users use the existing Table/Index diff generation.
Explicit REBUILD of a whole index is still rejected for partitioned indexes.
ONLINE, tablespace moves, compression ALTER, partition structure changes and complex IOTs are not supported.
No real-database connection or DDL execution took place.

OracleIndexPartitionLifecycleTest and OracleIndexStateTest verify metadata/XML/CREATE,
individual state changes and recovery in Table diffs, global indexes, quoted identifiers and rejection of unsupported configurations.
The first compilation needed the references to SchemaProperties and SchemaObjectProperties to be fixed, and then the 20 target tests passed.
All 242 Oracle tests, 149 command tests and 1 Gradle plugin test passed
(0 failures, errors or skips). core, PostgreSQL and H2 were not rerun this time.
git diff --check also succeeded. There are no intentional changes to generated files.

Commands run (all given --gradle-user-home .gradle-user-home):

```powershell
.\gradlew.bat :sqlapp-core-oracle:compileJava
.\gradlew.bat :sqlapp-core-oracle:test --tests '*OracleIndexPartitionLifecycleTest' --tests '*OracleIndexLifecycleTest' --tests '*OracleIndexStateTest'
.\gradlew.bat :sqlapp-core-oracle:test :sqlapp-command:test --tests 'com.sqlapp.data.db.command.generator.*' --tests 'com.sqlapp.data.db.command.migration.assessment.*Oracle*' :sqlapp-gradle-plugin:test --tests 'com.sqlapp.gradle.plugins.*Oracle*' --continue
```

Specification references:

- [ALTER INDEX](https://docs.oracle.com/en/database/oracle/oracle-database/19/sqlrf/ALTER-INDEX.html)
- [Managing Indexes](https://docs.oracle.com/en/database/oracle/oracle-database/26/admin/managing-indexes.html)
- [ALL_IND_SUBPARTITIONS](https://docs.oracle.com/en/database/oracle/oracle-database/18/refrn/ALL_IND_SUBPARTITIONS.html)
- [Oracle 10g Partition Maintenance](https://docs.oracle.com/cd/B12037_01/server.101/b10739/partiti.htm)

## 2026-10-16: index REBUILD options other than IOT, handled together

sqlapp-core-oracle combines tablespace moves and prefix/advanced compression changes of ordinary indexes into REBUILD.
The compression syntax and version checks of CREATE/REBUILD are shared in OracleIndexCompression, and
disabling compression generates NOCOMPRESS. Removing the tablespace is rejected instead of guessing a destination.
Even when state recovery and physical changes are specified together, REBUILD is not duplicated.
For the tablespace of a partitioned index itself, MODIFY DEFAULT ATTRIBUTES TABLESPACE changes only the default,
and actual segment moves generate individual REBUILDs from the tablespace diffs of partitions/subpartitions.

For non-composite partitions, move, compression change and recovery are combined into one REBUILD.
Composite compression rebuilds all subpartitions after MODIFY PARTITION of the parent.
The compression method of the children in the target model must match the parent, and an explicit USABLE is required after the physical rebuild.
Compression changes of individual subpartitions and physical moves of composite parents are rejected.
RENAME in a direct Index diff is also supported; when it is rebuilt at the same time, RENAME TO is generated last.
No feature was added to guess renames whose index name correspondence in the Table cannot be resolved.

ONLINE is specified with the existing TableOptions.setOnlineIndex(boolean/predicate), keeping the default false.
It applies to explicit and diff-derived REBUILDs, and handles ordinary indexes on 10g and subpartitions from 11g on.
It is rejected for indexes backing deferrable unique constraints, join indexes, bitmap indexes and Local hash segments.
The bitmap restriction is a conservative limit of this generator. JOIN_INDEX is kept from the existing bulk ALL_INDEXES SELECT.
Rebuilding Local hash segments rejects additional options other than TABLESPACE.
The existing version limits of advanced compression (LOW from 12c on, HIGH from 18c on) are kept.
There is no additional SELECT, real-database connection or DDL execution, and the IOT implementation is not changed.

Also fixed a common defect where assigning null to a tablespace reference was ignored.
At first SimpleBeanWrapper.setField was changed across the board, but 12 clone initializations in the whole of core that relied on the
traditional ignoring of null failed, so that change was reverted.
The final implementation adds an explicit setNullableField to SimpleBeanWrapper/SimpleBeanUtils,
used only by TableSpaceProperty. It allows explicit clearing of non-primitive references
while keeping the behavior of the existing setField, the clone contract of structural references and the rejection of primitive/null.
This defect affects several common models that use TableSpaceProperty, so
it was fixed in sqlapp-core rather than with a workaround inside the Dialect. Existing API signatures, XML format and dependencies are not changed.
There is a new auxiliary API and a behavior fix in that specifying null to the tablespace setter now actually takes effect.

OracleIndexRebuildOptionsTest verifies moves, compression and ONLINE for ordinary/partition/subpartition,
XML round trip, the order of combined operations, the default tablespace, rename, version boundaries and rejection of unsupported operations.
SimpleBeanReferenceNullTest verifies explicit null, rejection of invalid types, clone independence and legacy behavior.
The first failure of 4 Oracle target tests revealed the reference null problem, and after the final fix the target tests passed.
The final regression passed core 1191, PostgreSQL 300, H2 49, Oracle 254,
149 command tests and 1 Gradle plugin test (1944 in total, 0 failures, errors or skips).
In the last rerun, core/PostgreSQL/H2 had no changes and were UP-TO-DATE, using the previous successful result.
UNUSABLE changes on temporary tables are also explicitly rejected. git diff --check succeeded, and there are no intentional changes to generated files.
IOTs, lifecycles specific to special indexes, changes to partition bounds or counts, and real-database regeneration checks are out of scope.

Commands run (all given --gradle-user-home .gradle-user-home):

```powershell
.\gradlew.bat :sqlapp-core-oracle:compileJava
.\gradlew.bat :sqlapp-core:test --tests '*SimpleBeanReferenceNullTest' --tests '*SimpleBeanUtilsTest' --tests '*SimpleBeanWrapperTest' :sqlapp-core-oracle:test --tests '*OracleIndexRebuildOptionsTest' --tests '*OracleIndexPartitionLifecycleTest' --tests '*OracleIndexLifecycleTest'
.\gradlew.bat :sqlapp-core:test --tests '*SimpleBeanReferenceNullTest' --tests '*UniqueConstraintTest' --tests '*ExcludeConstraintTest' --tests '*CatalogTest' --tests '*TableTest4' :sqlapp-core-oracle:test --tests '*OracleIndexRebuildOptionsTest' --tests '*OracleIndexPartitionLifecycleTest' --tests '*OracleIndexLifecycleTest'
.\gradlew.bat :sqlapp-core:test :sqlapp-core-postgres:test :sqlapp-core-h2:test :sqlapp-core-oracle:test :sqlapp-command:test --tests 'com.sqlapp.data.db.command.generator.*' --tests 'com.sqlapp.data.db.command.migration.assessment.*Oracle*' :sqlapp-gradle-plugin:test --tests 'com.sqlapp.gradle.plugins.*Oracle*' --continue
```

Specification references:

- [ALTER INDEX](https://docs.oracle.com/en/database/oracle/oracle-database/19/sqlrf/ALTER-INDEX.html)
- [11g ALTER INDEX](https://docs.oracle.com/cd/B28359_01/server.111/b28286/statements_1009.htm)
- [10g ALTER INDEX](https://docs.oracle.com/cd/B13789_01/server.101/b10759/statements_1008.htm)

## 2026-10-16: regenerating Domain indexes and ALTER of parameters

The existing bulk ALL_INDEXES read in sqlapp-core-oracle keeps ITYP_OWNER, ITYP_NAME, PARAMETERS, DOMIDX_STATUS and DOMIDX_OPSTATUS
of Domain/FunctionDomain indexes.
This covers indexes that use indextypes such as Oracle Text/Spatial, as distinct from ordinary Schema Domains.
Non-partitioned Domain indexes from 10g on are regenerated from one column or an expression, INDEXTYPE IS owner.name and
the PARAMETERS string. The specifics of the Schema model are used, and public API, XML format and dependencies are not changed.

The parameter string is treated as an opaque string passed to ODCI. Trailing whitespace and quotes are kept,
and only the quotes of the SQL literal are escaped. Catalog values that contain newlines, CR or TAB are kept as UTF-8/Base64 in
oracle.index.domain.parametersBase64 to avoid normalization of XML attributes. Ordinary values are kept in PARAMETERS,
and when both exist the explicit PARAMETERS value takes priority. Invalid Base64/UTF-8 is rejected.
ODCI-specific parameter syntax and length limits imposed by the database character set need verification on a real database.

A PARAMETERS change in a Table/Index diff generates ALTER INDEX ... PARAMETERS instead of DROP/CREATE,
and a simultaneous rename becomes a separate RENAME TO. Removing parameters is not guessed; an explicit target string is required.
Explicit REBUILD is also available through the registered common entry point, but the CREATE PARAMETERS are not sent again,
because settings for CREATE are not necessarily valid as ODCI instructions for REBUILD.
ONLINE, partition configuration, attributes for ordinary indexes such as unique/compression/tablespace, and abnormal states of Domain indexes are explicitly rejected.
Indexes without a type or with an insufficient definition are not generated as ordinary indexes.

NORMAL/REV metadata is kept in BTree and oracle.index.reverse, and CREATE of non-partitioned BTree indexes
reproduces REVERSE. Join indexes reject CREATE because the common model has no FROM/join predicates, and
unsupported catalog index types also keep oracle.index.unmodeledType and reject CREATE.
The existing dedicated generation path for 23ai Vector/Hybrid Vector is kept. The IOT implementation is not changed.

OracleDomainIndexRecreationTest verifies metadata → XML → CREATE, parameter ALTER, REBUILD,
reverse-key, quotes, newlines and trailing whitespace, rejection of invalid settings and insufficient definitions, and one query for the bulk read.
The first target test revealed newlines being lost through XML attributes, and the storage format was fixed.
The handling of upper-case column names in the test mock and the expected schema decoration were also fixed, and the 12 target tests passed.
In the first run of all Oracle tests, 1 test failed because of an old expectation that FullText is generated as an ordinary BTree.
The old test was updated to verify rejection for a missing indextype, and the 22 target tests passed.
In the end, all 263 Oracle tests, 149 command tests and 1 Gradle plugin test passed
(0 failures, errors or skips). In the last rerun, command/plugin were UP-TO-DATE and used the previous successful result.
core, PostgreSQL and H2 were not rerun this time. git diff --check succeeded, and there are no intentional changes to generated files.
There is no additional SELECT, real-database connection or DDL execution. Recovery of Domain partitions/special states, complete DDL of Join indexes,
creation and dependency resolution of custom indextypes themselves, and partition structure changes are not supported.

Commands run (all given --gradle-user-home .gradle-user-home):

```powershell
.\gradlew.bat :sqlapp-core-oracle:compileJava
.\gradlew.bat :sqlapp-core-oracle:test --tests '*OracleDomainIndexRecreationTest' --tests '*Oracle23aiIndexReaderTest' --tests '*Oracle23aiCreateIndexFactoryTest'
.\gradlew.bat :sqlapp-core-oracle:test --tests '*OracleDomainIndexRecreationTest' --tests '*Oracle23aiIndexReaderTest'
.\gradlew.bat :sqlapp-core-oracle:test --tests '*OracleDomainIndexRecreationTest' --tests '*OracleAlterTableFactoryTest'
.\gradlew.bat :sqlapp-core-oracle:test :sqlapp-command:test --tests 'com.sqlapp.data.db.command.generator.*' --tests 'com.sqlapp.data.db.command.migration.assessment.*Oracle*' :sqlapp-gradle-plugin:test --tests 'com.sqlapp.gradle.plugins.*Oracle*' --continue
```

Specification references:

- [ALL_INDEXES](https://docs.oracle.com/en/database/oracle/oracle-database/19/refrn/ALL_INDEXES.html)
- [Building Domain Indexes](https://docs.oracle.com/en/database/oracle/oracle-database/12.2/addci/building-domain-indexes.html)
- [Oracle 10g ALTER INDEX](https://docs.oracle.com/cd/B13789_01/server.101/b10759/statements_1008.htm)

## 2026-10-16: partitions of Local Domain indexes

sqlapp-core-oracle keeps the per-partition PARAMETERS and DOMIDX_OPSTATUS of Domain/FunctionDomain indexes
from the existing bulk ALL_IND_PARTITIONS read. Values containing newlines and the like are kept in the same
optional UTF-8/Base64 specific as for the index itself, and ordinary values use PARAMETERS. The SELECT count does not increase.
For simple Local Domain indexes from Oracle 10g on,
INDEXTYPE IS ... LOCAL (PARTITION name PARAMETERS (...)) PARAMETERS (...) is generated.
Local partitions inherit their bounds from the table, so index CREATE does not generate VALUES LESS THAN and the like.

In Table/Index diffs, a partition-specific PARAMETERS change generates MODIFY PARTITION ... PARAMETERS.
UNUSABLE → USABLE generates REBUILD PARTITION, and USABLE/unspecified → UNUSABLE generates MODIFY PARTITION ... UNUSABLE.
Combining recovery with an explicit parameter change is merged into one REBUILD PARTITION ... PARAMETERS.
For recovery alone, the CREATE PARAMETERS are not sent again. Parameter changes of the index itself and rename are generated as separate SQL.

Operations that change structure, bounds or physical attributes at the same time, Global/composite Domain indexes, abnormal operation states,
ONLINE and REBUILD of a whole Local index are rejected. The partition clause of Domain CREATE cannot express the UNUSABLE state
directly, so CREATE in that state is explicitly rejected, and only diff operations on existing indexes are handled.
TABLESPACE/compression attributes for ordinary indexes are not silently converted to PARAMETERS but rejected.
Whether the indextype implements partition operations, and whether ODCI-specific parameters are valid, need confirmation on a real database.
IOT, the common Schema format and dependencies are not changed, and the only public API change is an added protected metadata hook.
No real-database connection or DDL execution took place.

OracleDomainIndexPartitionTest verifies metadata → XML → CREATE, keeping quotes/newlines/trailing whitespace,
no-op on XML round trip, partition parameter changes, state changes and recovery, and SQL merging and rejection boundaries for simultaneous changes.
The 15 target tests passed.
All 269 Oracle tests, 149 command tests and 1 Gradle plugin test passed
(0 failures, errors or skips). core, PostgreSQL and H2 were not rerun this time.
git diff --check also succeeded. There are no intentional changes to generated files.

Commands run (all given --gradle-user-home .gradle-user-home):

```powershell
.\gradlew.bat :sqlapp-core-oracle:compileJava
.\gradlew.bat :sqlapp-core-oracle:test --tests '*OracleDomainIndexPartitionTest' --tests '*OracleDomainIndexRecreationTest'
.\gradlew.bat :sqlapp-core-oracle:test :sqlapp-command:test --tests 'com.sqlapp.data.db.command.generator.*' --tests 'com.sqlapp.data.db.command.migration.assessment.*Oracle*' :sqlapp-gradle-plugin:test --tests 'com.sqlapp.gradle.plugins.*Oracle*' --continue
```

Specification references:

- [ALL_IND_PARTITIONS](https://docs.oracle.com/en/database/oracle/oracle-database/26/refrn/ALL_IND_PARTITIONS.html)
- [11g ALL_IND_PARTITIONS](https://docs.oracle.com/cd/B28359_01/server.111/b28320/statviews_1092.htm)
- [10g ALL_IND_PARTITIONS](https://docs.oracle.com/cd/B13789_01/server.101/b10755/statviews_1058.htm)
- [CREATE INDEX](https://docs.oracle.com/en/database/oracle/oracle-database/19/sqlrf/CREATE-INDEX.html)
- [ALTER INDEX](https://docs.oracle.com/en/database/oracle/oracle-database/19/sqlrf/ALTER-INDEX.html)

## 2026-10-16: complete DDL of special indexes and Global partition structure changes

Except for IOTs, the remaining items of sqlapp-core-oracle were handled together.
Complete DDL of JOIN indexes, unsupported catalog types and Domain indexes is read with DBMS_METADATA.GET_DDL('INDEX', name, owner)
in an additional bulk SELECT. No SELECT is issued per index.
It is read from 10g on, and older base Dialects do not issue the auxiliary SQL. No resolver change.
On 23ai it is read after the Vector/Hybrid check, keeping the dedicated generation path.

ORA-1031/31603 give a warning and keep the catalog metadata, and partial definitions are not applied.
Other errors and missing definitions on success are exceptions. JOIN indexes, unsupported types, composite Domain indexes and the like that require complete DDL keep
definitionRequired, and if it cannot be read they are rejected at generation. Simple Domain indexes can fall back to the traditional structured information.
Index has no common definition attribute, so complete DDL is kept in oracle.index.definitionBase64, and
definitionFingerprint verifies the model snapshot at read time. Reusing stale DDL after columns or names change is rejected.
XML round trip and Table CREATE use the same generation path, and 23ai annotations are not added twice.
Automatic schema conversion of complete DDL and conversion to lower versions are not done.
A public auxiliary utility and a protected reader hook were added, but existing API, XML format and dependencies are not changed.

Changes to partition bounds, count or method of ordinary Global RANGE/HASH indexes first validate the target CREATE and are
combined into DROP INDEX and CREATE INDEX. They are not operations that DROP tables or rows.
ONLINE, indexes backing constraints, and simultaneous changes with state or physical attributes are rejected.
The structure of Local indexes follows the base table, so bound changes to the index alone are rejected, and a change to the base table is required.
Global methods are limited to RANGE/HASH, and when there is an explicit HASH list, the PARTITIONS count is not generated twice.
HASH without a list requires a positive partition count.

Also fixed a defect that generated CREATE INDEX IF NOT EXISTS even for old Oracle.
It is generated only for 23ai and later, and for 19c, which does not identify RUs, features of 19.28 and later are not guessed.
Updated the handwritten expected SQL fixtures for 11g. There is no change to the IOT implementation, real-database connection or DDL execution.

OracleIndexDefinitionTest verifies one bulk query, zero queries for ordinary indexes, discarding partial results after insufficient privileges,
XML/Table CREATE, rejection of stale DDL and propagation of other errors.
OracleIndexStructureChangeTest verifies bound/count changes, HASH syntax, rejection of Local/simultaneous changes/constraints/ONLINE and
the version boundary of CREATE IF NOT EXISTS, and the 25 target tests passed.
The first request of the final rerun was not executed because the automatic approval review did not complete due to a usage limit; after the instruction to continue it was retried through the same approval path.
The retry succeeded, and all 281 Oracle tests, 149 command tests and 1 Gradle plugin test passed
(0 failures, errors or skips). core, PostgreSQL and H2 were not rerun this time.
git diff --check also succeeded. There are no intentional changes to generated files.

Commands run (all given --gradle-user-home .gradle-user-home):

```powershell
.\gradlew.bat :sqlapp-core-oracle:compileJava
.\gradlew.bat :sqlapp-core-oracle:test --tests '*OracleIndexDefinitionTest' --tests '*Oracle23aiIndexReaderTest'
.\gradlew.bat :sqlapp-core-oracle:test --tests '*OracleIndexStructureChangeTest' --tests '*OracleIndexDefinitionTest' --tests '*OracleIndexPartitionLifecycleTest'
.\gradlew.bat :sqlapp-core-oracle:test --tests '*OracleIndexStructureChangeTest' --tests '*OracleIndexDefinitionTest' --tests '*OracleAlterTableFactoryTest'
.\gradlew.bat :sqlapp-core-oracle:test :sqlapp-command:test --tests 'com.sqlapp.data.db.command.generator.*' --tests 'com.sqlapp.data.db.command.migration.assessment.*Oracle*' :sqlapp-gradle-plugin:test --tests 'com.sqlapp.gradle.plugins.*Oracle*' --continue
```

Specification references:

- [DBMS_METADATA for dependent indexes](https://docs.oracle.com/en/database/oracle/oracle-database/26/adjsn/handling-dependent-objects.html)
- [23ai CREATE INDEX](https://docs.oracle.com/en/database/oracle/oracle-database/23/sqlrf/img_text/create_index.html)
- [19c CREATE INDEX: 19.28 boundary](https://docs.oracle.com/en/database/oracle/oracle-database/19/sqlrf/CREATE-INDEX.html)

Real-database round-trip verification, creation of prerequisite objects such as custom indextypes/Text preferences, structural editing inside complete DDL,
and partition structure changes of Local indexes together with their base tables remain.

## 2026-10-16: RANGE partition SPLIT of Local indexes and the base table

For heap tables on Oracle 10g and later, a diff that splits a single simple RANGE partition in two is converted to
`ALTER TABLE ... SPLIT PARTITION ... AT (...) INTO (...) UPDATE INDEXES (...)`.
The new partition names and tablespaces of Local indexes are stated explicitly, and unchanged Global indexes are maintained in the same statement.
The upper bound of the original partition and the partitions before and after it are kept, avoiding row deletion by DROP/ADD.

The correspondence of index partitions is verified by position. Target Local indexes are limited to simple, uncompressed and explicitly USABLE ones.
Simultaneous changes of columns or index attributes, partition key changes, composite partitions, special indexes, ONLINE, IOT,
ADD/DROP/MERGE and so on are explicitly rejected on this path. The order and validity of bound expressions are left to Oracle's validation at run time.
No public API or setting was added. The metadata reader is not changed.

`OracleLocalPartitionSplitTest` verifies the SQL, keeping the following partitions, coexistence with Global indexes,
and rejection of upper bound and setting changes, UNUSABLE, column changes, ONLINE and IOT.
No connection to a real database or DDL execution took place. Creating prerequisites such as custom indextypes/Text preferences, and
Local partition structure changes other than SPLIT, remain.

Verification used Java 21 and the Gradle Wrapper. All 288 Oracle tests, 149 related command tests and 1 plugin test passed.
Commands run (`--gradle-user-home .gradle-user-home` was added to each command):

```powershell
.\gradlew.bat :sqlapp-core-oracle:test --tests '*OracleLocalPartitionSplitTest' --tests '*OracleIndexStructureChangeTest' --tests '*OracleAlterTableFactoryTest'
.\gradlew.bat :sqlapp-core-oracle:test :sqlapp-command:test --tests 'com.sqlapp.data.db.command.generator.*' --tests 'com.sqlapp.data.db.command.migration.assessment.*Oracle*' :sqlapp-gradle-plugin:test --tests 'com.sqlapp.gradle.plugins.*Oracle*' --continue
.\gradlew.bat :sqlapp-core-oracle:test
```

Specification: [SPLIT and UPDATE INDEXES in Oracle ALTER TABLE](https://docs.oracle.com/en/database/oracle/oracle-database/19/sqlrf/ALTER-TABLE.html).

## 2026-10-16: IOT regeneration, explicit options, MOVE and Local index MERGE

Added support for IOTs. IOTs on Oracle 10g and later read DBMS_METADATA.GET_DDL('TABLE',...)
in bulk for the target set, and store the complete CREATE TABLE DDL as UTF-8/Base64 in
`oracle.table.definitionBase64`. Table has no common definition property, so
the existing specifics format is used. For overflow/mapping, partitions, compression and internal segment details,
the complete DDL is output again, and the embedded columns, primary key and constraints are not generated twice.
Secondary indexes and comments are generated by other existing paths.

Insufficient privileges and invisible objects (ORA-01031/31603) give a warning and catalog reading continues,
and partially read DDL is not applied. Other errors and missing DDL are propagated.
The old 8/9 series Dialects do not run this additional query. From 23ai on, the snapshot is settled after annotations are read.
PCTTHRESHOLD and the prefix compression length of the IOT root are also read from existing catalog queries.

Complete DDL is paired with a fingerprint for change detection, and reapplying stale DDL to a model whose owner, columns,
constraints and so on have changed is rejected. Secondary indexes are not part of the complete TABLE DDL, so they can be managed separately.
Identifiers are not rewritten and SQL is not converted to another version. Structural ALTER of opaque IOTs is also explicitly rejected.

For simple IOTs in handwritten models, the following optional specifics can be given in addition to the existing `oracle.table.organization=INDEX`.

| Key (prefix `oracle.table.iot.`) | Content |
| --- | --- |
| `pctThreshold` | 1 to 50 |
| `compressionPrefixLength` | 1 to (number of primary key columns - 1) |
| `mapping` | `true`/`false`. true means MAPPING TABLE |
| `overflow` | `true`/`false`. true means OVERFLOW |
| `including` | An existing non-primary-key column when overflow=true |
| `overflowTableSpace` | The tablespace when overflow=true |

Unknown keys, invalid values, IOT options on heap tables, and INCLUDING with a missing column or a primary key column are rejected.
An isolated root tablespace change of a simple non-partitioned IOT generates `ALTER TABLE ... MOVE TABLESPACE`.
mapping, complex IOTs, ambiguous removal of the tablespace and simultaneous changes need a dedicated migration plan.

For simple RANGE partitions of heap tables with Local indexes, MERGE of two adjacent partitions into one was also added.
The upper bound and the partitions outside the change are kept, and `UPDATE INDEXES` maintains Local/global indexes.
The resulting partition names and tablespaces of Local indexes are specified. The same range and state checks as SPLIT apply.

The changes are in sqlapp-core-oracle and this document/the roadmap. The common model, existing public API, dependencies and
DialectResolver are not changed. A new OracleTableDefinition utility was added.
There is no real-database connection, DDL execution or intentional change to generated files.

What remains: creating prerequisite objects such as custom indextypes/Text preferences, structural editing inside opaque DDL,
ADD/DROP with Local indexes and the like, IOT partition operations and complex MOVE, and real-database round-trip verification.
This does not mean that support for all Oracle features including these is complete.

With Java 21 and the Gradle Wrapper, all 306 Oracle tests, 149 related command tests and 1 plugin test passed.
Failures, errors and skips were all 0. Real-database tests were not run.
This change is within the Oracle module, so the full core/PostgreSQL/H2 tests were not rerun.
Commands run (all with `--gradle-user-home .gradle-user-home` added):

```powershell
.\gradlew.bat :sqlapp-core-oracle:test --tests '*OracleIotDefinitionTest' --tests '*OracleIotIndexRecreationTest' --tests '*Oracle23aiTableReaderTest'
.\gradlew.bat :sqlapp-core-oracle:test --tests '*OracleLocalPartitionSplitTest' --tests '*OracleIotDefinitionTest'
.\gradlew.bat :sqlapp-core-oracle:test --tests '*OracleIotOptionsTest' --tests '*OracleIotIndexRecreationTest'
.\gradlew.bat :sqlapp-core-oracle:test --tests '*OracleIotDefinitionTest' --tests '*Oracle23aiCreateTableFactoryTest'
.\gradlew.bat :sqlapp-core-oracle:test :sqlapp-command:test --tests 'com.sqlapp.data.db.command.generator.*' --tests 'com.sqlapp.data.db.command.migration.assessment.*Oracle*' :sqlapp-gradle-plugin:test --tests 'com.sqlapp.gradle.plugins.*Oracle*' --continue
```

Specifications: [IOT CREATE options](https://docs.oracle.com/en/database/oracle/oracle-database/21/sqlrf/CREATE-TABLE.html),
[IOT ALTER and restrictions on partitioned index maintenance](https://docs.oracle.com/en/database/oracle/oracle-database/12.2/sqlrf/ALTER-TABLE.html),
[MERGE partition](https://docs.oracle.com/en/database/oracle/oracle-database/19/vldbg/maintenance-partition-tables-indexes.html).

## 2026-10-16: Local index ADD/DROP and IOT partition maintenance

Added a dedicated planner to the high-level entry point of Table ALTER. The common model, configuration formats, public API,
dependencies, MetadataReaders and DialectResolver are not changed.
The scope is simple RANGE, limited to Oracle 10g and later for heap tables and Oracle 12c and later for IOTs.
Readers of older versions and ordinary table ALTER outside this scope keep the existing path.

- ADD: a diff that keeps the existing partitions and adds one at the end becomes `ADD PARTITION ... VALUES LESS THAN`.
  For Local indexes, Oracle's behavior of adding a partition with the same name as the table partition is used, and RENAME PARTITION and
  REBUILD PARTITION TABLESPACE follow where needed. When the tablespace is omitted, the index default is inherited.
  Conflicts with the automatic name, adding after MAXVALUE, and UNUSABLE/compression/extra attributes on the new segment are rejected.
- DROP: a diff that removes one existing partition and leaves the rest identical is returned as an explicit DROP.
  Removal of the corresponding Local index partitions is also verified. heap tables use UPDATE INDEXES, IOTs UPDATE GLOBAL INDEXES.
  The SqlOperation type is DROP, and the removed partition is kept in original. This SQL also deletes the rows of that partition.
  If a MERGE that keeps the rows is intended, model the merged partition with a new name.
  Removing the last partition and simultaneous changes to other partitions or Local segments are rejected.
- If the existing `TableOptions.allowAddPartition`/`allowDropPartition` is false, generation of the corresponding SQL is explicitly rejected.
- IOT SPLIT/MERGE: when ordinary Global secondary indexes do not change, one partition can be split in two or two adjacent ones merged.
  The upper bound is kept, and UPDATE INDEXES, which cannot be used with IOTs, is not added.
- IOT MOVE PARTITION: generates a tablespace change of one partition. Ordinary Local/global secondary indexes
  are not changed. Oracle's logical ROWIDs keep the indexes USABLE.
  Performance tuning by updating the ROWID guesses of secondary indexes after the move is not done by this processing.

Simultaneous changes to partition keys, types and defaults, table columns and constraints, index attributes, composite partitions and special indexes are rejected.
ONLINE also needs a dedicated plan. The ordering of bound expressions and the privileges and referential constraints of the real database are validated by Oracle at run time.

Even for models with complete IOT DDL, the verified partition diffs above can be generated without using the stale CREATE statement.
Generation does not change the before/after models. The saved CREATE DDL of after remains the old snapshot, so
to generate CREATE later, the metadata must be read again to update the definition.
If the snapshot of before itself is stale, or other structural changes are mixed in, it is rejected.

`OracleTablePartitionMaintenanceTest` verifies the SQL, Local correspondence, DROP operation type, settings, version boundaries,
name conflicts, upper bounds, unknown changes and IOT snapshots. The existing Local SPLIT/MERGE and IOT definition tests were also run.
During verification, compileTestJava failed once because of ambiguous overloads with a null argument in the added tests, fixed by specifying the String type.
The added test for the identifier quoting setting also revealed missing inheritance, fixed by moving to the common builder creation path that applies the setting.
Real-database and external database tests were not run. There are no intentional changes to generated files.
In the final verification, all 321 Oracle tests, 149 related command tests and 1 plugin test passed, with 0 failures, errors and skips.
The changes are confined to Oracle, so the full core/PostgreSQL/H2 tests were not rerun this time.

Commands run (`--gradle-user-home .gradle-user-home` was added to each command):

```powershell
.\gradlew.bat :sqlapp-core-oracle:compileJava
.\gradlew.bat :sqlapp-core-oracle:test --tests '*OracleTablePartitionMaintenanceTest' --tests '*OracleLocalPartitionSplitTest' --tests '*OracleIotDefinitionTest' --tests '*OracleAlterTableFactoryTest'
.\gradlew.bat :sqlapp-core-oracle:test --tests '*OracleTablePartitionMaintenanceTest'
.\gradlew.bat :sqlapp-core-oracle:test :sqlapp-command:test --tests 'com.sqlapp.data.db.command.generator.*' --tests 'com.sqlapp.data.db.command.migration.assessment.*Oracle*' :sqlapp-gradle-plugin:test --tests 'com.sqlapp.gradle.plugins.*Oracle*' --continue
```

What remains: creating prerequisites for custom indextypes/Text preferences, SPLIT/MERGE with IOT Local secondary indexes,
composite/hash/list partitions, complex root MOVE, structural editing inside opaque DDL, and real-database round-trip verification.

Specifications: [Automatic Local index names for ADD in Oracle 11g](https://docs.oracle.com/html/E26088_01/statements_3001.htm),
[IOT ALTER restrictions in Oracle 12.2](https://docs.oracle.com/en/database/oracle/oracle-database/12.2/sqlrf/ALTER-TABLE.html),
[Oracle partition maintenance](https://docs.oracle.com/en/database/oracle/oracle-database/19/vldbg/maintenance-partition-tables-indexes.html).

## 2026-10-16: SPLIT/MERGE of IOT Local indexes and SQL round trip of anonymous PL/SQL

For simple RANGE IOTs on Oracle 12c and later, added SPLIT/MERGE with ordinary uncompressed Local secondary indexes.
The main ALTER TABLE does not get UPDATE INDEXES, and
following SqlOperations maintain the target Local segments. Global secondary indexes are not changed, as before.

Assuming that IOT SPLIT/MERGE can make Local index partitions UNUSABLE and that Oracle assigns their names,
the targets are resolved in bulk by owner/index/partition position. All Local indexes are combined into one
`SELECT ... BULK COLLECT`. This is resolution needed when the generated DDL runs;
it does not add SELECTs to MetadataReaders or per-object reads.

The number of targets, the total number of index partitions, name conflicts with segments outside the target and temporary name conflicts are verified before renaming.
The actual names returned by Oracle are first changed to deterministic temporary names and then to the result names in the model.
This handles the cases where Oracle assigns automatic names and where names are swapped within the targets.
If the state is USABLE, REBUILD is done. If UNUSABLE is requested, MODIFY PARTITION UNUSABLE is generated explicitly,
and if a tablespace change is also requested, the tablespace is applied first with REBUILD.
Identifiers also escape double quotes at run time, and string literals for catalog lookups escape single quotes.
When the Schema is omitted it is resolved with CURRENT_SCHEMA, and the existing identifier quoting setting is also reflected.
When the segment tablespace is omitted and the default tablespace of the index can be resolved from the model, that value is used.
Even when identifiers contain the template's reserved strings, they are kept as data.

Partitions of Local indexes outside the change, root attributes and the partition key are kept.
Target segments are limited to explicit USABLE/UNUSABLE and bounds, names, tablespaces and uncompressed attributes.
Compression, composite partitions, unknown physical attributes or states, ambiguous correspondence and ONLINE are still rejected.
The before/after models and complete DDL snapshots are not changed, and the rejection of reusing stale CREATE DDL is kept.

The main added tests are 13 in `OracleIotLocalIndexMaintenanceTest` and 3 in `OracleSqlSplitterTest`.
They verify the generated SQL, single bulk resolution, multiple Local indexes, name conflict checks, state and tablespace, XML, defaults and quoting settings,
reserved strings inside literals, round trip through generated SQL files, and rejection of unsupported attributes.
Commands run (`--gradle-user-home .gradle-user-home` was added to each command):

```powershell
.\gradlew.bat :sqlapp-core-oracle:compileJava
.\gradlew.bat :sqlapp-core-oracle:test --tests '*OracleIotLocalIndexMaintenanceTest' --tests '*OracleSqlSplitterTest' --tests '*OracleLocalPartitionSplitTest' --tests '*OracleTablePartitionMaintenanceTest'
.\gradlew.bat :sqlapp-core-oracle:test :sqlapp-command:test --tests 'com.sqlapp.data.db.command.generator.*' --tests 'com.sqlapp.data.db.command.migration.assessment.*Oracle*' :sqlapp-gradle-plugin:test --tests 'com.sqlapp.gradle.plugins.*Oracle*' --continue
```

Final verification: all 337 Oracle tests, 149 related command tests and 1 plugin test passed. Failures, errors and skips were 0.
There were no changes to common code, so the full core/PostgreSQL/H2 tests were not rerun this time.

OracleSqlSplitter reads an anonymous DECLARE/BEGIN as one statement up to a standalone `/` line outside literals and comments.
The trailing semicolon needed for JDBC execution is kept, and a missing slash is a clear error.
The existing splitting of CREATE PROCEDURE and the like is kept. It was tested that a generated SQL file containing the new PL/SQL
round-trips into two statements: the main ALTER TABLE and the following anonymous block.

Only sqlapp-core-oracle and documents changed. There is no new public API and no change to the common model, configuration formats, dependencies,
MetadataReaders or DialectResolver. No real database was connected, so compilation and execution of the PL/SQL on Oracle
have not been verified. Oracle DDL commits, so if later processing fails, the main partition operation and
some renames may already be complete. This SQL generator does not guarantee atomic execution or automatic resume.

Findings from investigating custom indextypes/Text preferences:

- `OracleSchemaReader.newOperatorClassReader()` is null, and there is no Schema collection for Oracle INDEXTYPEs.
  `Type` is an actual CREATE TYPE and `OperatorClass` is a PostgreSQL operator class, so they are not used as substitutes.
- `ODCIIndexGetMetadata` of a custom indextype is an extension point that returns implementation-specific information not in the dictionary for Export/Import.
  It is not assumed that GET_DDL('INDEX') alone can read the settings of arbitrary custom implementations.
- Oracle Text's `CTX_REPORT.CREATE_INDEX_SCRIPT` returns a SQL*Plus script including preferences, but
  it renames the preferences. It cannot simply be combined with existing CREATE INDEX DDL that refers to the original PARAMETERS.
  A design that represents the prerequisite information and the corresponding index DDL together, and handles dependency order, duplication and lifecycle of shared prerequisites, remains.

This investigation is not treated as completing the implementation of automatic regeneration of prerequisite information. What remains is this prerequisite model, compressed Local indexes,
composite/hash/list partitions, complex root MOVE and opaque DDL editing, and real-database round-trip verification.

Specifications: [Local index states after IOT SPLIT](https://docs.oracle.com/en/database/oracle/oracle-database/18/vldbg/maintenance-partition-tables-indexes.html),
[ODCIIndexGetMetadata](https://docs.oracle.com/en/database/oracle/oracle-database/19/addci/extensible-indexing-interface.html),
[CTX_REPORT.CREATE_INDEX_SCRIPT](https://docs.oracle.com/en/database/oracle/oracle-database/19/ccref/CTX_REPORT-package.html).

## 2026-10-16: compressed Local secondary indexes and root MOVE of simple IOTs with saved DDL

Added prefix compression, ADVANCED LOW/HIGH and explicit NOCOMPRESS to the Local index maintenance after IOT SPLIT/MERGE.
Generation and validation use the existing `OracleIndexCompression` and `OracleIndexPartitionCompression`.
It is verified that prefix/advanced compression is enabled on the root, the prefix length, the Bitmap restriction and the existing Dialect boundaries.
The scope is ordinary Local secondary indexes of simple RANGE IOTs. Following the existing boundaries, LOW is from 12c on and HIGH from 18c on.

The effective compression setting of result segments is also resolved from the default of the parent index, and REBUILD states the compression clause explicitly.
If the source segment or the parent default is compressed, REBUILD is done even when the result state is UNUSABLE, to
apply compression and tablespace, and then the state is changed to UNUSABLE. For an UNUSABLE request where everything is uncompressed and there is no physical change,
no unnecessary REBUILD is added. The structure of bulk catalog resolution and two-step rename is kept, with no additional SELECT.

An isolated root tablespace change of a simple non-partitioned IOT can be generated even for a model with saved CREATE DDL.
The snapshot of before is verified, and `ALTER TABLE ... MOVE TABLESPACE` is output instead of rerunning the stale CREATE DDL.
Known primary key prefix compression is kept with COMPRESS n. When the primary key is embedded in the complete DDL,
a duplicate PK model is not required. Simultaneous editing of the saved DDL itself, simultaneous changes to columns, constraints and so on,
an unknown destination, partitioned/complex/mapping configurations and Bitmap secondary indexes are rejected.
The stale DDL of after is kept as it is, and the existing protection that re-CREATE requires reading the metadata again is kept.

Only sqlapp-core-oracle and documents changed. Public API, the common model, configuration formats, dependencies,
MetadataReaders and DialectResolver are not changed.
Added 5 tests to `OracleIotLocalIndexMaintenanceTest` and 4 to `OracleIotOptionsTest`,
verifying inheritance and removal of compression, version boundaries, UNUSABLE, invalid prefixes, opaque root MOVE, rejection of definition edits and destinations,
and the path that does not require entering the primary key inside complete DDL twice. The earlier test of rejecting opaque structural ALTER
was updated to verify an unsupported column addition instead of a simple tablespace change.

Commands run (`--gradle-user-home .gradle-user-home` was added to each command):

```powershell
.\gradlew.bat :sqlapp-core-oracle:test --tests '*OracleIotOptionsTest' --tests '*OracleIotLocalIndexMaintenanceTest' --tests '*OracleIotDefinitionTest' --tests '*OracleAlterTableFactoryTest'
.\gradlew.bat :sqlapp-core-oracle:test :sqlapp-command:test --tests 'com.sqlapp.data.db.command.generator.*' --tests 'com.sqlapp.data.db.command.migration.assessment.*Oracle*' :sqlapp-gradle-plugin:test --tests 'com.sqlapp.gradle.plugins.*Oracle*' --continue
```

Final verification: all 346 Oracle tests, 149 related command tests and 1 plugin test passed. Failures, errors and skips were 0.
There were no changes to common code, so the full core/PostgreSQL/H2 tests were not rerun this time.

No connection to a real database or compilation/execution of PL/SQL on Oracle took place. There are no intentional changes to generated files.
Automatic regeneration of prerequisite objects, composite/hash/list partitions, complex/mapping root MOVE,
structural editing inside opaque DDL and real-database round-trip verification remain.

Specifications: [ALTER INDEX and partition compression](https://docs.oracle.com/en/database/oracle/oracle-database/21/sqlrf/ALTER-INDEX.html),
[IOT MOVE and overflow/mapping restrictions](https://docs.oracle.com/en/database/oracle/oracle-database/19/sqlrf/ALTER-TABLE.html).

## 2026-10-17: ADD/DROP PARTITION of simple LIST tables and Local indexes

For heap tables on Oracle 10g and later, the Local index maintenance planner handles changes that add one simple LIST partition at the end
or remove one. ADD generates `VALUES (...)`, and the rename and tablespace change of the automatically generated
Local index partitions are handled with the same checks as the existing RANGE path.
DROP verifies removal of the corresponding Local index partitions and generates `UPDATE INDEXES`.
DROP deletes rows. The existing allowAddPartition/allowDropPartition are respected.

ADD when a DEFAULT partition already exists is rejected. The string value `'DEFAULT'` is
not treated as the DEFAULT keyword. Duplicate values and type validity of value lists are validated by Oracle.
LIST configurations of IOTs, composite partitions, LIST SPLIT/MERGE and value editing, and simultaneous index changes are not supported.
Compression or UNUSABLE on new Local segments is rejected as before.
MetadataReaders, DialectResolver, the common model, public API and dependencies are not changed.

Added 4 tests to `OracleTablePartitionMaintenanceTest`. Commands run:

```powershell
.\gradlew.bat :sqlapp-core-oracle:test --tests '*OracleTablePartitionMaintenanceTest' --gradle-user-home .gradle-user-home
.\gradlew.bat :sqlapp-core-oracle:test :sqlapp-command:test --tests 'com.sqlapp.data.db.command.generator.*' --tests 'com.sqlapp.data.db.command.migration.assessment.*Oracle*' :sqlapp-gradle-plugin:test --tests 'com.sqlapp.gradle.plugins.*Oracle*' --continue --gradle-user-home .gradle-user-home
```

Final verification: all 350 Oracle tests, 149 related command tests and 1 plugin test passed. Failures, errors and skips were 0.
The first compile failure, caused by an added version boundary test referring to a DialectHolder constant that does not exist,
was resolved by changing it to the existing defaultDialect and rerunning.
No connection to or execution on a real database took place. There were no changes to common code, and the full core/PostgreSQL/H2 tests were not rerun.
There are no intentional changes to generated files. Automatic regeneration of prerequisite objects, composite/HASH partitions,
LIST SPLIT/MERGE, complex IOT MOVE and real-database round-trip verification remain.
Specification: [Oracle ALTER TABLE and restrictions on LIST partitions](https://docs.oracle.com/en/database/oracle/oracle-database/19/sqlrf/ALTER-TABLE.html).

## 2026-10-17: LIST SPLIT/MERGE with Local indexes

For heap tables on Oracle 10g and later, splitting a simple LIST partition in two and merging two partitions at adjacent positions
were integrated into the existing RANGE planner. `SPLIT PARTITION ... VALUES (...)` and
`MERGE PARTITIONS ... INTO PARTITION ... UPDATE INDEXES (...)` are generated, stating the
segment names and tablespaces of ordinary Local indexes explicitly. Global indexes are not allowed to change and are maintained by the same UPDATE INDEXES.

Only ordinary string, national string, numeric and NULL literals of a single partition key are compared.
Commas and doubled apostrophes inside quoted strings are kept, and value order and outer whitespace are ignored.
Equivalence of numeric notations, collation and expression evaluation are not guessed. It is verified that the split result has no duplicates and keeps
exactly the original set of values, and the correspondence between the value sets of Local indexes and table partitions is verified too.
Splitting DEFAULT requires DEFAULT on the right side, and the reverse merge also keeps DEFAULT.
Validity that depends on types and collation, and value conflicts with other partitions, need Oracle's validation.

Merging targets two partitions adjacent in the array. A diff that removes one partition without changing the surviving partition at all is
interpreted, as before, as a DROP that deletes rows. A row-preserving merge into DEFAULT needs a diff that can be told apart from DROP,
such as giving the result partition a new name. Multiple keys, tuples, expressions, datetime literals, composite partitions,
special indexes, compressed segments, UNUSABLE and ONLINE are not supported on this path.
Only sqlapp-core-oracle and documents changed. Public API, models, configuration formats, MetadataReaders,
DialectResolver and dependencies are not changed. A builder that reflects the existing options is used,
keeping the identifier quoting setting in RANGE/LIST partition operations.

Added 9 tests to `OracleListPartitionSplitTest`. Commands run:

```powershell
.\gradlew.bat :sqlapp-core-oracle:test --tests '*OracleListPartitionSplitTest' --tests '*OracleLocalPartitionSplitTest' --tests '*OracleTablePartitionMaintenanceTest' --gradle-user-home .gradle-user-home
.\gradlew.bat :sqlapp-core-oracle:test :sqlapp-command:test --tests 'com.sqlapp.data.db.command.generator.*' --tests 'com.sqlapp.data.db.command.migration.assessment.*Oracle*' :sqlapp-gradle-plugin:test --tests 'com.sqlapp.gradle.plugins.*Oracle*' --continue --gradle-user-home .gradle-user-home
```

Final verification: all 359 Oracle tests, 149 related command tests and 1 plugin test passed. Failures, errors and skips were 0.
No connection to a real database or SQL execution took place. There were no changes to common code, and the full core/PostgreSQL/H2 tests were not rerun.
There are no intentional changes to generated files. Composite/HASH partitions, complex IOT MOVE,
automatic regeneration of prerequisite objects, LIST with multiple keys, expressions or non-adjacent merges, and real-database round-trip verification remain.
Specifications: [Oracle 10g ALTER TABLE](https://docs.oracle.com/cd/B19306_01/server.102/b14200/statements_3001.htm),
[LIST SPLIT/MERGE and DEFAULT](https://docs.oracle.com/en/database/oracle/oracle-database/19/vldbg/maintenance-partition-tables-indexes.html).

## 2026-10-17: ADD/COALESCE of simple HASH tables and Local index maintenance

For simple HASH heap tables on Oracle 10g and later, diffs that add one partition at the end or remove one are handled.
ADD generates `ADD PARTITION name [TABLESPACE name] UPDATE INDEXES`, preventing Local indexes from becoming
UNUSABLE because of rehashing. Conflicts with the automatic name of the new Local segment are rejected, and where needed
a rename and a REBUILD for the tablespace change follow. Without an explicit tablespace change, the index default is inherited.

Removing the last partition generates `COALESCE PARTITION UPDATE INDEXES`. Oracle redistributes the rows of the last partition
to the remaining partitions, so this is not converted to a DROP PARTITION that deletes rows.
The operation type is ALTER, and it is verified that the remaining table partitions and Local segments do not change.
Tables without Local indexes and tables with only Global indexes also use this path. Simultaneous changes to Global indexes are rejected.

The existing allowAddPartition/allowDropPartition control ADD/COALESCE respectively.
COALESCE keeps the rows but reduces the partition count, so it is conservatively subject to allowDropPartition.
An explicit partition list is required, and removing a partition in the middle, removing all partitions, several simultaneous changes,
bounds, IOT, composite partitions, table/Local index compression, UNUSABLE Local segments, special indexes,
ONLINE and simultaneous changes to columns and so on are rejected as unsupported on this path.

Only sqlapp-core-oracle and documents changed. The common model, public API, configuration formats, dependencies,
MetadataReaders and DialectResolver are not changed. The defaultDialect for 8/9 rejects this generation, and
10g and later use the same inherited implementation. There is no additional metadata SELECT.
Added 10 tests to `OracleHashPartitionMaintenanceTest`. Commands run:

```powershell
.\gradlew.bat :sqlapp-core-oracle:test --tests '*OracleHashPartitionMaintenanceTest' --tests '*OracleTablePartitionMaintenanceTest' --gradle-user-home .gradle-user-home
.\gradlew.bat :sqlapp-core-oracle:test :sqlapp-command:test --tests 'com.sqlapp.data.db.command.generator.*' --tests 'com.sqlapp.data.db.command.migration.assessment.*Oracle*' :sqlapp-gradle-plugin:test --tests 'com.sqlapp.gradle.plugins.*Oracle*' --continue --gradle-user-home .gradle-user-home
```

Final verification: all 369 Oracle tests, 149 related command tests and 1 plugin test passed. Failures, errors and skips were 0.
No connection to or execution on a real database took place. There were no changes to common code, and the full core/PostgreSQL/H2 tests were not rerun.
There are no intentional changes to generated files. Composite partitions, compression and advanced physical attributes of HASH,
complex IOT MOVE, automatic regeneration of prerequisite objects, LIST with multiple keys or expressions, and real-database round-trip verification remain.
Specifications: [Oracle 10g ALTER TABLE](https://docs.oracle.com/cd/B19306_01/server.102/b14200/statements_3001.htm),
[Oracle ALTER TABLE: HASH ADD/COALESCE](https://docs.oracle.com/en/database/oracle/oracle-database/19/sqlrf/ALTER-TABLE.html).

## 2026-10-17: DROP of composite partitions and HASH COALESCE

Changes to composite heap tables are verified by a dedicated planner. RANGE-HASH/RANGE-LIST are from Oracle 10g on,
and the other RANGE/LIST/HASH combinations are conservatively from 12c on.
MetadataReaders and DialectResolver are not changed, and older Dialects reject these as unsupported operations.

The supported operations are diffs that remove one parent partition, or one subpartition from one parent.
RANGE/LIST generate `DROP PARTITION`/`DROP SUBPARTITION ... UPDATE INDEXES`, which delete rows.
HASH allows only the last one and generates `COALESCE PARTITION`, which redistributes rows, or
`MODIFY PARTITION parent COALESCE SUBPARTITION ... UPDATE INDEXES`.
DROP has the operation type DROP and COALESCE ALTER. All respect allowDropPartition.

It is verified that the remaining elements, parent attributes, partition keys, types, template/default and Global indexes do not change.
For Local indexes, the correspondence of parent/child counts and the removed position is verified, and a diff that removes only the corresponding segments is required.
HASH COALESCE requires an explicit USABLE state on the Local subpartitions, so state changes are not hidden.
The name in DROP SUBPARTITION must resolve uniquely across the whole table.
Tables without Local indexes also go through this planner. There is no additional SELECT and no change to dependencies, public API, the common model or
configuration formats. The changed modules are only sqlapp-core-oracle and documents.

Removing all partitions or all subpartitions, editing in several places, IOT, special indexes, ONLINE,
ADD/SPLIT/MERGE, and template changes combined with editing are rejected as unsupported on this path.
When rows should be kept on DROP, it is not automatically reinterpreted as MERGE.

Added 12 tests to `OracleCompositePartitionMaintenanceTest`. The first compile failure in a type comparison and
an NPE when replacing partitioning in a test fixture were fixed, and the target tests were rerun.
Commands run:

```powershell
.\gradlew.bat :sqlapp-core-oracle:test --tests '*OracleCompositePartitionMaintenanceTest' --tests '*OracleTablePartitionMaintenanceTest' --tests '*OracleHashPartitionMaintenanceTest' --gradle-user-home .gradle-user-home
.\gradlew.bat :sqlapp-core-oracle:test :sqlapp-command:test --tests 'com.sqlapp.data.db.command.generator.*' --tests 'com.sqlapp.data.db.command.migration.assessment.*Oracle*' :sqlapp-gradle-plugin:test --tests 'com.sqlapp.gradle.plugins.*Oracle*' --continue --gradle-user-home .gradle-user-home
```

Final verification: all 381 Oracle tests, 149 related command tests and 1 plugin test passed. Failures, errors and skips were 0.
No connection to or execution on a real database took place. There were no changes to common code, and the full core/PostgreSQL/H2 tests were not rerun.
There are no intentional changes to generated files. Composite ADD/SPLIT/MERGE, advanced physical attribute editing,
complex IOT MOVE, automatic regeneration of prerequisite objects, LIST with multiple keys or expressions, and real-database round-trip verification remain.
Specifications: [Oracle DROP PARTITION/SUBPARTITION](https://docs.oracle.com/en/database/oracle/oracle-database/18/sqlrf/ALTER-TABLE.html),
[HASH COALESCE SUBPARTITION](https://docs.oracle.com/en/database/oracle/oracle-database/19/sqlrf/ALTER-TABLE.html).

## 2026-10-17: subpartition ADD to an existing parent

Added support for diffs that add one RANGE/LIST/HASH subpartition at the end of an existing parent of a composite heap table.
RANGE-HASH/RANGE-LIST are from Oracle 10g on, and RANGE-RANGE and LIST-LIST conservatively from 12c on.
`ALTER TABLE ... MODIFY PARTITION ... ADD SUBPARTITION ... UPDATE INDEXES` is generated.
When there are Local indexes, `(index (SUBPARTITION name [TABLESPACE name]))` is stated explicitly,
so the name Oracle would assign is not guessed. Changes to Global indexes, existing Local segments and other parents/children are rejected.

The added element may have only a name, bound and tablespace, and the Local side additionally needs an explicit USABLE state.
The correspondence of Local/table types, counts and new bounds, name conflicts, and keeping existing parent attributes, keys and template/default are verified.
For HASH, the existing affected Local segments also need USABLE and are maintained by UPDATE INDEXES during rehashing.
An existing DEFAULT in LIST, MAXVALUE or a missing bound in RANGE, compressed root/parent/index, IOT, ONLINE,
several simultaneous additions and simultaneous editing are rejected on this path. Duplicate values, ordering and types are validated by Oracle.
allowAddPartition is used, controlled independently of allowDropPartition.

Only sqlapp-core-oracle and documents changed. Public API, the common model, configuration formats, dependencies,
MetadataReaders and DialectResolver are not changed, and there is no additional SELECT.
Added 6 tests to the existing test class. The first test found insufficient verification of Global index changes, fixed with
explicit verification per index. Whitespace differences in SQL are normalized in comparison.
Commands run:

```powershell
.\gradlew.bat :sqlapp-core-oracle:test --tests '*OracleCompositePartitionMaintenanceTest' --gradle-user-home .gradle-user-home
.\gradlew.bat :sqlapp-core-oracle:test :sqlapp-command:test --tests 'com.sqlapp.data.db.command.generator.*' --tests 'com.sqlapp.data.db.command.migration.assessment.*Oracle*' :sqlapp-gradle-plugin:test --tests 'com.sqlapp.gradle.plugins.*Oracle*' --continue --gradle-user-home .gradle-user-home
```

Final verification: all 387 Oracle tests, 149 related command tests and 1 plugin test passed. Failures, errors and skips were 0.
No connection to or execution on a real database took place. The full core/PostgreSQL/H2 tests were not rerun because common code did not change.
There are no intentional changes to generated files. Composite parent ADD, composite SPLIT/MERGE, advanced physical attribute editing,
complex IOT MOVE, automatic regeneration of prerequisite objects, LIST with multiple keys or expressions, and real-database round-trip verification remain.
Specifications: [Oracle ADD SUBPARTITION](https://docs.oracle.com/cd/B19306_01/server.102/b14200/statements_3001.htm),
[UPDATE INDEXES syntax](https://docs.oracle.com/en/database/oracle/oracle-database/19/sqlrf/img_text/update_all_indexes_clause.html),
[Specifying Local subpartitions](https://docs.oracle.com/en/database/oracle/oracle-database/19/sqlrf/img_text/update_index_subpartition.html).

## 2026-10-17: ADD of composite RANGE/LIST parent partitions

Added support for diffs that add one RANGE/LIST parent partition at the end of a composite heap table.
The new parent states its subpartition list explicitly, so names generated from the template are not guessed.
RANGE-HASH/RANGE-LIST are from 10g on, and the others keep the existing conservative boundary of 12c and later.
`ADD PARTITION ... (SUBPARTITION ...) UPDATE INDEXES` is generated, and for Local indexes
`index (PARTITION name (SUBPARTITION name ...))` states the parent and child segment names and optional tablespaces explicitly.

It is verified that the bound of the new table/Local parent and the count, order and bounds of its children match, and that existing parents, children, index attributes,
Global indexes, keys and template/default do not change. Conflicts between added child names and existing elements,
adding after DEFAULT/MAXVALUE, a missing subpartition list, compressed root/index, new physical attributes,
UNUSABLE added Local segments, IOT, ONLINE, several additions and simultaneous editing are rejected.
The state of a new Local parent may be unspecified, N/A or USABLE, and children accept only an explicit USABLE.
ADD of HASH parents stays unsupported. Value types, ordering and duplicates need Oracle's validation.
allowAddPartition is respected, and tables without Local indexes use the same planner.

Only sqlapp-core-oracle and documents changed. There is no change to public API, the common model, configuration formats, dependencies,
MetadataReaders or DialectResolver, and no additional SELECT.
Added 6 tests to the existing test class. Commands run:

```powershell
.\gradlew.bat :sqlapp-core-oracle:test --tests '*OracleCompositePartitionMaintenanceTest' --gradle-user-home .gradle-user-home
.\gradlew.bat :sqlapp-core-oracle:test :sqlapp-command:test --tests 'com.sqlapp.data.db.command.generator.*' --tests 'com.sqlapp.data.db.command.migration.assessment.*Oracle*' :sqlapp-gradle-plugin:test --tests 'com.sqlapp.gradle.plugins.*Oracle*' --continue --gradle-user-home .gradle-user-home
```

Final verification: all 393 Oracle tests, 149 related command tests and 1 plugin test passed. Failures, errors and skips were 0.
No connection to or execution on a real database took place. Common code did not change, so the full core/PostgreSQL/H2 tests were not rerun.
There are no intentional changes to generated files. Composite HASH parent ADD, composite SPLIT/MERGE, advanced physical attribute editing,
complex IOT MOVE, automatic regeneration of prerequisite objects, LIST with multiple keys or expressions, and real-database round-trip verification remain.
Specifications: [Composite parent ADD and Local indexes](https://docs.oracle.com/en/database/oracle/oracle-database/18/sqlrf/ALTER-TABLE.html),
[Specifying parents and children in UPDATE INDEXES](https://docs.oracle.com/en/database/oracle/oracle-database/19/sqlrf/img_text/update_index_partition.html).

## 2026-10-17: fixed partition regeneration in ordinary CREATE TABLE

OracleCreateTableFactory did not call OracleCreatePartitioningFactory, so
the partition information of the Schema was missing from the SQL of ordinary CREATE TABLE. At the end of addOption the
registered common detail path is now called, adding the partition clause after the columns, constraints and table/LOB options.
The regeneration path of IOTs that use complete DDL still uses that complete DDL.

Fixed the invalid VALUES IN of LIST to VALUES. For composite parents that omit the child list, empty parentheses are not generated,
leaving it to Oracle's defaults of one HASH child, a DEFAULT LIST child and a MAXVALUE RANGE child.
HASH subPartitionSize is output as SUBPARTITIONS n, and an explicit child list overrides the default count for that parent.
0 or negative counts, child counts for non-HASH and partitioning of temporary tables are explicitly rejected.

Only sqlapp-core-oracle and documents changed. There is no change to public API, the common model, configuration formats, dependencies,
MetadataReaders or DialectResolver. It is inherited from the existing basic CREATE path, and
LIST generation is verified on 10g/12c/26ai. No new version-specific syntax is added.
Added 8 OraclePartitionRecreationTest cases, verifying from actual CREATE TABLE rather than the detail alone.
The first test confirmed the missing call, and after connecting it the whitespace difference was fixed and the tests rerun.

```powershell
.\gradlew.bat :sqlapp-core-oracle:test --tests '*OraclePartitionRecreationTest' --tests '*OracleCreateTableFactoryTest' --gradle-user-home .gradle-user-home
.\gradlew.bat :sqlapp-core-oracle:test :sqlapp-command:test --tests 'com.sqlapp.data.db.command.generator.*' --tests 'com.sqlapp.data.db.command.migration.assessment.*Oracle*' :sqlapp-gradle-plugin:test --tests 'com.sqlapp.gradle.plugins.*Oracle*' --continue --gradle-user-home .gradle-user-home
```

Final verification: all 401 Oracle tests, 149 related command tests and 1 plugin test passed. Failures, errors and skips were 0.
No connection to or execution on a real database took place. Common code was not changed, so the full core/PostgreSQL/H2 tests were not rerun.
There are no intentional changes to generated files. For advanced Oracle-specific extensions and real-database verification, see the classification at the top.
Specification: [Partitions and default subpartitions in CREATE TABLE](https://docs.oracle.com/en/database/oracle/oracle-database/18/sqlrf/CREATE-TABLE.html).

## 2026-10-17: input validation of partition CREATE

On the path that connected partition generation to ordinary CREATE TABLE, a missing key, a missing RANGE/LIST list,
a missing bound, a bound given for HASH and unsupported parent partition types became explicit errors.
Compression of table partitions/subpartitions that structured generation cannot output is also rejected instead of silently dropped.
The existing index partition compression is left to its dedicated generator and is not included in the rejection.
Only the Oracle module and documents changed. There is no change to public API, the common model, reading or version resolution.
Added 2 tests to OraclePartitionRecreationTest. The ambiguous null overload in the first compile was fixed with a String cast.

```powershell
.\gradlew.bat :sqlapp-core-oracle:test --tests '*OraclePartitionRecreationTest' --gradle-user-home .gradle-user-home
.\gradlew.bat :sqlapp-core-oracle:test :sqlapp-command:test --tests 'com.sqlapp.data.db.command.generator.*' --tests 'com.sqlapp.data.db.command.migration.assessment.*Oracle*' :sqlapp-gradle-plugin:test --tests 'com.sqlapp.gradle.plugins.*Oracle*' --continue --gradle-user-home .gradle-user-home
```

Final verification: all 403 Oracle tests, 149 related command tests and 1 plugin test passed. Failures, errors and skips were 0.
In the first full run, 1 test failed because a HASH index test fixture still had a bound meant for RANGE.
It was fixed to a correct HASH model without bounds, and the target tests and the full run were rerun and passed.
No real database. Common code was not changed, so the full core/PostgreSQL/H2 tests were not rerun.
There are no intentional changes to generated files. A comprehensive audit of CREATE version boundaries per construct and of advanced attributes is not complete.

## 2026-10-17: CREATE/ALTER version boundaries of composite partitions

OraclePartitionVersions shares the decisions for CREATE and composite ALTER.
RANGE-LIST does not leak into the common 8/9 Dialect and is conservatively from 10g on, and LIST-* and RANGE-RANGE from 11g on.
11g and 11gR2 are separate inheritance lines, so both are allowed. Support for HASH-* can be confirmed in the 12.2 documentation, but
the current Oracle12c also represents 12.1, so it is limited to 18c and later. This corrects the earlier blanket permission for 12c.
The old Dialect behavior of basic RANGE/HASH and the existing RANGE-HASH is kept.
Metadata Readers and DialectResolver, public API, the common model, configuration formats and dependencies are not changed.
Only sqlapp-core-oracle and documents changed. It is not assumed that real databases up to 12.2 are supported.

Added 3 CREATE boundary tests, also verifying that composite HASH COALESCE is rejected on 12c and succeeds on 18c.
The first test revealed an overlooked 11gR2 inheritance line, which was fixed and rerun.

```powershell
.\gradlew.bat :sqlapp-core-oracle:test --tests '*OraclePartitionRecreationTest' --tests '*OracleCompositePartitionMaintenanceTest' --gradle-user-home .gradle-user-home
.\gradlew.bat :sqlapp-core-oracle:test :sqlapp-command:test --tests 'com.sqlapp.data.db.command.generator.*' --tests 'com.sqlapp.data.db.command.migration.assessment.*Oracle*' :sqlapp-gradle-plugin:test --tests 'com.sqlapp.gradle.plugins.*Oracle*' --continue --gradle-user-home .gradle-user-home
```

Final verification: all 406 Oracle tests, 149 related command tests and 1 plugin test passed. Failures, errors and skips were 0.
No real database. There were no changes to common code, and the full core/PostgreSQL/H2 tests were not rerun.
There are no intentional changes to generated files. The comprehensive audit of advanced attributes and real-database round-trip verification are not complete.
Specifications: [Partitioning methods in 11g](https://docs.oracle.com/cd/E24693_01/server.11203/e16541/partition.htm),
[Composite HASH methods in 12.2](https://docs.oracle.com/en/database/oracle/oracle-database/12.2/vldbg/partition-concepts.html).

## 2026-10-17: regenerating physical attributes of RANGE/LIST parent partitions

Compared the physical attributes that OracleTableReader keeps in specifics with the CREATE output.
PCT_FREE/PCT_USED/INI_TRANS/MAX_TRANS/LOGGING of RANGE/LIST parent partitions, and
the STORAGE attributes extent, freelist, PCT_INCREASE and BUFFER_POOL, are output with the existing OracleSqlBuilder.
Non-numeric input, invalid LOGGING/BUFFER_POOL values and unknown non-null attributes are explicitly rejected.
Numeric ranges and effectiveness depending on the tablespace management method need verification on Oracle.

Physical attributes cannot be given directly on HASH parents and subpartitions, so if they are specified on this structured path they are rejected.
This also applies to inherited attributes read from the catalog; automatically judging equivalence with the inheritance source is not supported.
Also stopped outputting an invalid COMMENT= from the remarks of table partitions, making it an explicit error.
Unsupported attributes such as compression and INTERVAL need the existing dedicated representation or future implementation, and are not ignored.
The existing compression and state generation of index partitions is not touched.

Only sqlapp-core-oracle and documents changed. There is no change to public API, the common model, configuration formats, reading, version resolution or dependencies,
and no additional SELECT. Added 3 tests.

```powershell
.\gradlew.bat :sqlapp-core-oracle:test --tests '*OraclePartitionRecreationTest' --gradle-user-home .gradle-user-home
.\gradlew.bat :sqlapp-core-oracle:test :sqlapp-command:test --tests 'com.sqlapp.data.db.command.generator.*' --tests 'com.sqlapp.data.db.command.migration.assessment.*Oracle*' :sqlapp-gradle-plugin:test --tests 'com.sqlapp.gradle.plugins.*Oracle*' --continue --gradle-user-home .gradle-user-home
```

Final verification: all 409 Oracle tests, 149 related command tests and 1 plugin test passed. Failures, errors and skips were 0.
In the first full run, 3 old ALTER tests failed because they specified an inline COMMENT=.
The invalid specification was removed from the Oracle fixtures and expected SQL, and the target tests and the full run were rerun and passed.
No real database. The full core/PostgreSQL/H2 tests were not rerun because common code did not change.
There are no intentional changes to generated files. A comprehensive audit including the resolution of inherited physical attributes, and real-database round-trip verification, remain.
Specifications: [physical_attributes_clause](https://docs.oracle.com/en/database/oracle/oracle-database/21/sqlrf/physical_attributes_clause.html),
[Attribute restrictions on HASH/subpartitions](https://docs.oracle.com/en/database/oracle/oracle-database/18/sqlrf/CREATE-TABLE.html).

## 2026-10-17: resolving inherited physical attributes of HASH/subpartitions

Made re-CREATE possible when physical attributes of HASH/subpartitions read from the catalog match the values inherited from the table or the parent.
For subpartitions, the parent's explicit value takes priority, and otherwise the table's value is used.
HASH parents use the table's value. Leading zeros of numbers are normalized, and YES/TRUE and NO/FALSE of LOGGING are treated as equal.
Matching inherited values are not output again in the DDL of HASH/subpartitions. The defaults of the table and parent are generated and kept.
An unknown inheritance source, mismatching values and invalid attributes are explicitly rejected, and database defaults are not guessed.

Only sqlapp-core-oracle and documents changed. There is no change to public API, the shared model, configuration formats, Readers, the Resolver or
dependencies, and no additional SELECT. The internal processing of the existing CREATE Factory was extended.
Added 3 tests to OraclePartitionRecreationTest, verifying table defaults for HASH, parent priority, STORAGE inheritance and mismatches.

```powershell
.\gradlew.bat :sqlapp-core-oracle:test --tests '*OraclePartitionRecreationTest' --gradle-user-home .gradle-user-home
.\gradlew.bat :sqlapp-core-oracle:test :sqlapp-command:test --tests 'com.sqlapp.data.db.command.generator.*' --tests 'com.sqlapp.data.db.command.migration.assessment.*Oracle*' :sqlapp-gradle-plugin:test --tests 'com.sqlapp.gradle.plugins.*Oracle*' --continue --gradle-user-home .gradle-user-home
```

No real database. The full core/PostgreSQL/H2 tests were not rerun because shared code did not change.
There are no intentional changes to generated files.

Final verification: all 412 Oracle tests, 149 related command tests and 1 plugin test passed. Failures, errors and skips were 0.

### Scope confirmed by this audit and items on hold

The defects found in this partition regeneration audit, namely the missing call, LIST syntax, default children, HASH counts, version boundaries,
and keeping/inheriting physical attributes, were fixed. The tests go through ordinary CREATE and are not judged by the detail alone.
This is not treated as establishing full compatibility with Oracle as a whole or that every ALTER syntax can be executed.
Real-Oracle round-trip verification of reading and re-CREATE of basic objects has not been done either.

The scope treated as fixed as unsupported is composite HASH parent ADD, composite SPLIT/MERGE, structured editing of advanced compression, INTERVAL and similar,
complex IOT MOVE, editing inside opaque DDL, LIST with multiple keys or expressions, and
automatic regeneration of prerequisite objects such as custom indextypes/Text preferences.
These are not to keep being added automatically as new required constructs; for now they are recorded as explicit limitations.

## 2026-10-17: regenerating NULL compression values and remote synonyms

The common partition/subpartition processing of OracleTableReader treated COMPRESSION=NULL as
compressed. It was fixed so that compression is not inferred from NULL, keeping the existing interpretation of DISABLED/ENABLED.
No new catalog columns or SQL were added, and the target versions and query count do not change.
Added a test that goes from a mocked catalog row through the Reader and regenerates ordinary CREATE TABLE without a compression clause.

The private/public synonym Readers kept DB_LINK, but the CREATE Factories did not output it.
Added an internal target generator shared by both Factories, generating `FOR schema.object@dblink`.
Targets without an owner are also allowed, and local references work as before. The domain of a DB link is not mistaken for a schema and
quoted separately. The standard ASCII identifier/domain form is validated, rejecting empty values, whitespace, quotes, SQL fragments and the like.
Special link forms outside this validation are not treated as supported. No connection, link creation or credential handling is done.

Only sqlapp-core-oracle and documents changed. No change to public API, the common model, configuration formats, dependencies or the Resolver.
It is inherited from the existing basic Dialect, so there is no new version-specific syntax.
Added 2 Reader tests and 5 synonym generation tests. The first run failed on contains in the ResultSet mock and the
wildcard type of the Factory, but the test helpers were fixed and rerun.

```powershell
.\gradlew.bat :sqlapp-core-oracle:test --tests '*OracleSynonymRecreationTest' --tests '*OracleTablePartitionCompressionTest' --gradle-user-home .gradle-user-home
.\gradlew.bat :sqlapp-core-oracle:test :sqlapp-command:test --tests 'com.sqlapp.data.db.command.generator.*' --tests 'com.sqlapp.data.db.command.migration.assessment.*Oracle*' :sqlapp-gradle-plugin:test --tests 'com.sqlapp.gradle.plugins.*Oracle*' --continue --gradle-user-home .gradle-user-home
```

Final verification: all 419 Oracle tests, 149 related command tests and 1 plugin test passed. Failures, errors and skips were 0.
No real database. The full core/PostgreSQL/H2 tests were not rerun because shared code did not change.
There are no intentional changes to generated files. A comprehensive check of all objects and all ALTER paths and a real-database round trip are not complete.
Specification: [Remote targets in CREATE SYNONYM](https://docs.oracle.com/en/database/oracle/oracle-database/19/sqlrf/CREATE-SYNONYM.html).

## 2026-10-17: diff changes of synonyms and PUBLIC DROP

There was no ALTER Factory registration for private/public synonyms, so the CREATE Factories were also registered for diff changes.
They are resolved from the modified state through the ordinary registry path, and changes to only the target owner, object name or DB link
are generated as CREATE OR REPLACE SYNONYM. The SQL operation type is ALTER, and no change returns no SQL.
The same target generation and validation as the existing CREATE path are used. Changes to the name, owner or other attributes are rejected and
are not reinterpreted as an unconditional DROP/CREATE. When Oracle does not allow OR REPLACE, for example because of dependents of a type synonym,
it fails at run time. No feature to change dependents or privileges automatically is added.

The DROP audit also found that the generic Factory generated the invalid keyword PUBLICSYNONYM.
Registered OracleDropPublicSynonymFactory, which generates DROP PUBLIC SYNONYM.
Private DROP keeps the existing, correct generic Factory.

Only sqlapp-core-oracle and documents changed. No change to existing public API, the shared model, configuration formats, Readers, the Resolver or
dependencies. A dedicated DROP Factory class was added. It is inherited from the basic Dialect by older versions too.
Added 5 tests to the existing synonym tests, verifying ordinary Modified state resolution, the ALTER type, remote → local,
identity rejection, no change and private/public DROP. The first DROP test found the invalid keyword, and
after adding the dedicated Factory the target tests passed.

```powershell
.\gradlew.bat :sqlapp-core-oracle:test --tests '*OracleSynonymRecreationTest' --gradle-user-home .gradle-user-home
.\gradlew.bat :sqlapp-core-oracle:test :sqlapp-command:test --tests 'com.sqlapp.data.db.command.generator.*' --tests 'com.sqlapp.data.db.command.migration.assessment.*Oracle*' :sqlapp-gradle-plugin:test --tests 'com.sqlapp.gradle.plugins.*Oracle*' --continue --gradle-user-home .gradle-user-home
```

Final verification: all 424 Oracle tests, 149 related command tests and 1 plugin test passed. Failures, errors and skips were 0.
No real database. There were no changes to shared code, and the full core/PostgreSQL/H2 tests were not rerun.
There are no intentional changes to generated files. A comprehensive audit of all objects and all ALTER paths and a real-database round trip are not complete.
Specification: [Oracle CREATE SYNONYM and restrictions on OR REPLACE](https://docs.oracle.com/en/database/oracle/oracle-database/19/sqlrf/CREATE-SYNONYM.html).

## 2026-10-17: audit of sequence options and multi-word DROP

Confirmed through the registry that PACKAGE BODY/TYPE BODY are generated correctly by the existing dedicated Factories, and
added regression tests that go through the old Dialect, 10g and 26ai. DROP implementations where no error was confirmed are not changed.

SCALE/EXTEND/SESSION of Sequences were silently dropped on old Dialects, and invalid boolean values were treated as false.
They are now validated in the basic CREATE Factory, and valid settings are allowed only in the existing Factory for 18c and later.
Invalid boolean values and EXTEND without SCALE are explicitly rejected. Unspecified and explicit false keep compatibility with old versions.
The existing 18c clause generation, Readers and Resolver are not changed, and there is no additional SELECT.
No change to existing API, the common model, configuration formats or dependencies. Only the Oracle module and documents changed.

Added 3 Sequence tests and 1 multi-word DROP test. Commands run:

```powershell
.\gradlew.bat :sqlapp-core-oracle:test --tests '*OracleSequenceOptionsTest' --tests '*OracleMultiwordDropTest' --gradle-user-home .gradle-user-home
.\gradlew.bat :sqlapp-core-oracle:test :sqlapp-command:test --tests 'com.sqlapp.data.db.command.generator.*' --tests 'com.sqlapp.data.db.command.migration.assessment.*Oracle*' :sqlapp-gradle-plugin:test --tests 'com.sqlapp.gradle.plugins.*Oracle*' --continue --gradle-user-home .gradle-user-home
```

Final verification: all 428 Oracle tests, 149 related command tests and 1 plugin test passed. Failures, errors and skips were 0.
In the first full run, 1 existing test that expected SCALE to be ignored on old versions failed, so
it was updated to expect explicit rejection, and the target tests and the full run were rerun and passed.
That valid settings and invalid values on old versions are now errors is an intentional behavior change.
No real database. Shared code was not changed, and the full core/PostgreSQL/H2 tests were not rerun.
There are no intentional changes to generated files. A comprehensive audit of all objects and all ALTER paths and a real-database round trip are not complete.

## 2026-10-17: heap partition change path without Local indexes

For simple RANGE/LIST tables without Local indexes, the old ALTER path generated invalid ADD syntax and
DROP without UPDATE INDEXES. They are unified into the same verified planner, which
handles one ADD/DROP, splitting in two and merging two partitions from 10g on.
With only Global indexes or no indexes, row-preserving SPLIT/MERGE is also generated.
When there is no Local index clause, only UPDATE INDEXES is output, without empty parentheses.
When there are Local indexes, the segment name and tablespace specifications and the existing checks are kept.

Conversions of partitioning between null and non-null do not output the old path's invalid ALTER TABLE PARTITION BY and the like but
require an explicit Oracle migration plan. Conversions that newer Oracle versions allow are not treated as automatically implemented either.
Several additions other than at the end and the like are also rejected as outside the supported scope. The old common 8/9 Dialect rejects this maintenance path.
4 old tests expected invalid SQL, so they were changed to explicit rejection, and UPDATE INDEXES was added to the DROP expectations.
Unused past fixtures were not deleted.

Only sqlapp-core-oracle and documents changed. No change to existing public API, the shared model, configuration formats, Readers, the Resolver or
dependencies. No additional SELECT. Added 4 OracleHeapPartitionMaintenanceTest cases.

```powershell
.\gradlew.bat :sqlapp-core-oracle:test --tests '*OracleHeapPartitionMaintenanceTest' --tests '*OracleLocalPartitionSplitTest' --tests '*OracleAlterTableFactoryTest' --gradle-user-home .gradle-user-home
.\gradlew.bat :sqlapp-core-oracle:test :sqlapp-command:test --tests 'com.sqlapp.data.db.command.generator.*' --tests 'com.sqlapp.data.db.command.migration.assessment.*Oracle*' :sqlapp-gradle-plugin:test --tests 'com.sqlapp.gradle.plugins.*Oracle*' --continue --gradle-user-home .gradle-user-home
```

Final verification: all 432 Oracle tests, 149 related command tests and 1 plugin test passed. Failures, errors and skips were 0.
No real database. Shared code was not changed, and the full core/PostgreSQL/H2 tests were not rerun.
There are no intentional changes to generated files. A comprehensive check of advanced conversions and all operation paths and a real-database round trip are not complete.

## 2026-10-17: columns, restrictions, comments and diff changes of ordinary views

Ordinary views used the generic Factory and did not regenerate the model's column name list and CHECK OPTION/READ ONLY.
Added and registered OracleCreateViewFactory, generating `CREATE VIEW name (columns) AS statement` and
`WITH CHECK OPTION/READ ONLY [CONSTRAINT name]`. The new specifics are
`oracle.view.checkConstraint`/`oracle.view.readOnlyConstraint`, whose value is the constraint name, or unnamed for an empty string.
Combining both restrictions, a missing body, and combining a complete definition with a separate restriction are rejected. A complete definition is kept on its own.
Table/column comments are generated as separate operations with Oracle's COMMENT ON TABLE/COLUMN.

The V/O constraints of ALL_CONSTRAINTS are aggregated and JOINed to the existing views.sql, matched by owner and view name.
It stays one list query and adds no N+1. Only DECODE, which also works on old Oracle, and existing dictionary columns are used.
The Oracle8 dictionary also has V/O constraints, so no version-specific Reader is added.

Registered ALTER for ordinary views; changes to the body, column names or restrictions are generated with CREATE OR REPLACE VIEW.
The operation type is ALTER, and no change produces no SQL. Owner/name changes, unsupported attributes and duality view diffs are rejected.
Cases that change only metadata such as column count or types without changing the body are also rejected.
Simple column renames are handled by re-CREATE. A comment change alone generates only COMMENT operations,
and removal states IS NULL explicitly. Changing only the body or column names while the complete definition stays the same is rejected.
Oracle's revalidation of dependents and restrictions on OR REPLACE apply at run time. Privileges and dependents are not changed automatically.

The ordinary view path of the 23ai Factory inherits this Factory, and the duality-specific CREATE is unchanged.
Only sqlapp-core-oracle and documents changed. There is no change to existing API, the shared model, dependencies or the Resolver.
A dedicated Factory and specifics were added. 8 Reader and SQL tests were added in total, verifying
one query for two views, XML round trip, quoting of column and constraint names, comments, the ALTER type, identity rejection and rejection of type changes.
The first test run was rerun after fixing the inherited return type of View, SQL whitespace and the handling of specifics diff labels.
The common IF NOT EXISTS option for ordinary views does not generate a clause, as before.

```powershell
.\gradlew.bat :sqlapp-core-oracle:test --tests '*OracleViewRecreationTest' --tests '*Oracle26aiDualityViewTest' --gradle-user-home .gradle-user-home
.\gradlew.bat :sqlapp-core-oracle:test :sqlapp-command:test --tests 'com.sqlapp.data.db.command.generator.*' --tests 'com.sqlapp.data.db.command.migration.assessment.*Oracle*' :sqlapp-gradle-plugin:test --tests 'com.sqlapp.gradle.plugins.*Oracle*' --continue --gradle-user-home .gradle-user-home
```

Final verification: all 440 Oracle tests, 149 related command tests and 1 plugin test passed. Failures, errors and skips were 0.
No real database. There were no changes to shared code, and the full core/PostgreSQL/H2 tests were not rerun.
There are no intentional changes to generated files. A comprehensive check of all objects and all ALTER paths and a real-database round trip are not complete.
Specifications: [V/O constraints in Oracle8](https://docs.oracle.com/cd/A58617_01/server.804/a58242/ch2.htm),
[Why ALL_VIEWS alone cannot determine CHECK OPTION](https://docs.oracle.com/en/database/oracle/oracle-database/26/sqlrf/Oracle-Compliance-To-Core-SQL2011.html).

## 2026-10-17: replacing complete definitions of functions/procedures and validating directory input

PostgreSQL registers function ALTER, but Oracle had no change path for functions/procedures.
Registered OracleAlterRoutineFactory for both types, outputting the updated complete definition with CREATE OR REPLACE.
The operation type is ALTER, and no DROP is generated. Default arguments, AUTHID, the body and named END are kept as they are.
The kind, name and owner in the DDL header are checked against the model, and if the model has an owner it is qualified explicitly.
Quoted names and periods in names are also treated as a single identifier. The original model and the target definition are not changed.

A diff with both original and target is required, and identity changes, a definition that was not updated, edits to the model body
alone and header mismatches are rejected. The traditional forms with and without CREATE are handled, but forms this header validation does not interpret,
such as EDITIONABLE or a leading comment, are rejected as unsupported.
Version compatibility of SQL/PLSQL bodies and revalidation of dependents when the signature changes need execution checks on Oracle.
This Factory does not parse or rewrite arbitrary PLSQL, and does not change dependents or privileges automatically.

Directory paths were already quoted correctly by the existing sqlChar. NULL or blank paths no longer produce invalid DDL but
are explicit errors. Tests for apostrophes in paths and for DROP were added; the actual filesystem and
database directory objects are not changed.

Only sqlapp-core-oracle and documents changed. Existing API, the shared model, configuration formats, Readers, the Resolver and
dependencies are not changed, and a dedicated ALTER Factory was added. Old Dialects inherit the same basic syntax.
Added 4 routine replacement tests and 2 directory tests. Commands run:

```powershell
.\gradlew.bat :sqlapp-core-oracle:test --tests '*OracleRoutineReplacementTest' --tests '*OracleRoutineRecreationTest' --tests '*OracleDirectoryRecreationTest' --gradle-user-home .gradle-user-home
.\gradlew.bat :sqlapp-core-oracle:test :sqlapp-command:test --tests 'com.sqlapp.data.db.command.generator.*' --tests 'com.sqlapp.data.db.command.migration.assessment.*Oracle*' :sqlapp-gradle-plugin:test --tests 'com.sqlapp.gradle.plugins.*Oracle*' --continue --gradle-user-home .gradle-user-home
```

Final verification: all 446 Oracle tests, 149 related command tests and 1 plugin test passed. Failures, errors and skips were 0.
No real database. There were no changes to shared code, and the full core/PostgreSQL/H2 tests were not rerun.
There are no intentional changes to generated files. A comprehensive check of all operation paths and a real-database round trip are not complete.

## 2026-10-17: routine arguments generated from the model

- The scope is FUNCTION/PROCEDURE generation from the existing base Oracle Dialect up to 26ai. The path that uses complete DDL is kept.
- `OracleSqlBuilder.argument` generates the argument name, mode and type in that order. Fixed the former duplicated OUT, output after the type and INOUT notation, generating IN OUT.
- Argument names are quoted as identifiers, and `defaultValue` of IN arguments is kept as a DEFAULT expression. Defaults on OUT/IN OUT, and arguments with a missing name or type, are explicit errors.
- Public API, Schema XML and metadata SQL are not changed. There is no additional SELECT or access to an external database.
- `OracleRoutineArgumentsTest` verifies the old base/10g/26ai, quoted identifiers, string and numeric defaults, modes, omission of type constraints and invalid input. The existing tests for regeneration and replacement of complete DDL are also run.
- Syntax reference: [Oracle PL/SQL Subprograms](https://docs.oracle.com/en/database/oracle/oracle-database/18/lnpls/plsql-subprograms.html). Compilation and execution on a real Oracle have not been verified.
- Results: 449 Oracle module tests, 149 related Command tests and 1 Gradle Plugin test passed (0 failures, errors or skips). After the tests of the target classes, the whole module and the related tests were run.

## 2026-10-17: regeneration and privilege verification on a real Docker database

- Environment: Oracle Free 23 on local Testcontainers (`gvenzl/oracle-free:23-slim-faststart`). Container reuse is disabled, and existing containers, external databases and production data are not changed.
- Added to `OracleMetadataReaderTest`: read → Schema XML → DROP/re-CREATE → call for FUNCTION/PROCEDURE generated from the model. Quoted argument names, DEFAULT expressions and OUT/IN OUT values are actually verified.
- An IOT (with OVERFLOW) and a named READ ONLY view are also read → XML → re-CREATEd, checking data retrieval through the view, the constraint name and the catalog state of the IOT/OVERFLOW.
- In a case where only SELECT is granted on a materialized view of another owner, even when DBMS_METADATA rejects reading the DDL, the QUERY is kept and reading continues. A new connection after granting SELECT_CATALOG_ROLE can read the complete DDL. The role is revoked and the test objects are dropped.
- Fixed defects found on the real database: reading the LONG column TRIGGER_BODY of triggers twice causes ORA-17027, so the result of a single read is reused. ALL_VIEWS.TEXT already contains WITH READ ONLY/CHECK OPTION, so it is separated at read time so as not to duplicate the separately modeled restriction clause. Added regression tests that distinguish strings, quoted identifiers, comments and Oracle's q-quoting.
- Updated the checks of FUNCTION/PROCEDURE/PACKAGE in the existing integration tests to definition, the current complete DDL representation. There is no change to public API, XML format, dependencies or the number of metadata queries.
- Results: 450 Oracle unit tests passed. After running all 22 integration tests on Oracle 23 and confirming 21 passed and 1 READ ONLY regeneration failed, all 5 metadata tests passed after the fix and the added privilege case. Together with the 18 non-metadata tests that passed in the full integration run, 23 different tests were confirmed to pass on Oracle 23 (not a single full rerun).
- On the pinned Oracle 26ai image `gvenzl/oracle-free:23.26.3-slim-faststart`, all 5 tests also passed: Dialect resolution, routine/IOT/view regeneration, materialized view privilege switching, reading a representative schema and constant query counts. Failures, errors and skips were 0. Afterwards it was confirmed that no Docker containers were running.
- The 149 related Command tests and 1 Gradle Plugin test were also run after the fix and passed with 0 failures, errors or skips. There are no changes to tracked generated output, dependency versions or public settings.
- The rerun procedure and the pinned 26ai image are documented in `sqlapp-core-dialect-test/README.md`. Real-database compatibility with older Oracle versions and guarantees for unsupported advanced DDL operations in general are not part of this verification.

Main commands run (on Windows, replace `./gradlew` with `.\gradlew.bat`):

```shell
# All Oracle integration tests. The first run failed 1 test because of duplicated READ ONLY generation.
./gradlew :sqlapp-core-oracle:test :sqlapp-core-dialect-test:dockerTest --tests 'com.sqlapp.data.db.dialect.test.oracle.*' --gradle-user-home .gradle-user-home
# After the fix and the added privilege case. 450 unit tests and 5 metadata tests passed.
./gradlew :sqlapp-core-oracle:test :sqlapp-core-dialect-test:dockerTest --tests 'com.sqlapp.data.db.dialect.test.oracle.OracleMetadataReaderTest' --gradle-user-home .gradle-user-home
# 5 metadata tests on 26ai passed.
./gradlew :sqlapp-core-dialect-test:dockerTest --tests 'com.sqlapp.data.db.dialect.test.oracle.OracleMetadataReaderTest' -PoracleTestImage=gvenzl/oracle-free:23.26.3-slim-faststart -PoracleExpectedDialect=26ai --gradle-user-home .gradle-user-home
# 149 related Command tests and 1 Gradle Plugin test passed.
./gradlew :sqlapp-command:test --tests 'com.sqlapp.data.db.command.generator.*' --tests 'com.sqlapp.data.db.command.migration.assessment.*Oracle*' :sqlapp-gradle-plugin:test --tests 'com.sqlapp.gradle.plugins.*Oracle*' --continue --gradle-user-home .gradle-user-home
```

## 2026-10-17: running RANGE partition maintenance on a real database

- Added `OraclePartitionMaintenanceTest` to `sqlapp-core-dialect-test`. In addition to the existing SQL string checks, for both a heap table and an IOT, the diff of Table models read from the real catalog is passed to the standard ALTER Factory to run SPLIT/MERGE.
- The MERGE diff is built from the model read again after SPLIT. After each operation, it is checked that the keys and values of the original 3 rows are kept, and the names, order and USABLE state of the local index partitions. For the IOT, the name resolution, two-step RENAME and REBUILD of the generated PL/SQL are also run.
- The 2 tests on Oracle Free 23 passed. The first run failed both because the added test itself called commit unnecessarily under autocommit; after removing the call and rerunning, both passed with 0 failures, errors or skips. No fix to the implementation was needed.
- The same 2 SPLIT/MERGE tests also passed on the pinned 26ai image. In addition, 2 cases verifying ADD/DROP for an ordinary table and an IOT were prepared, checking that row 220 added to P3 disappears after DROP, that the original 3 rows are kept, and the local index state and the VALID/N/A state of global indexes. On Oracle 23 these 2 additional tests also passed (run separately from SPLIT/MERGE, so 4 kinds of cases passed in total).
- The 2 additional ADD/DROP tests on 26ai also passed. The final result is 4 different cases on each of Oracle 23 and 26ai, 8 in total, passing (on each version run as 2 for SPLIT/MERGE and 2 for ADD/DROP). Failures, errors and skips were 0, and each Gradle invocation was BUILD SUCCESSFUL. There was no change to implementation code, so the unit, Command and Plugin tests that passed last time were not rerun. After the tests it was also confirmed that no Docker containers were running.
- The first read of a partitioned IOT took a long time; when the state of the test connection was checked, DBMS_METADATA's XML retrieval SQL against Oracle's internal `SYS.KU$_PIOTABLE_VIEW` was running. It was not stalled on lock waits, and the test finished eventually. DDL retrieval was not skipped and session settings were not changed without evidence.
- Only Docker tests and documents changed. Public API, Schema representation, DDL generation and dependency versions are not changed. The ordinary test/check/build tasks do not start Docker tests. Reuse of test containers is disabled, and existing containers, external databases and production data are out of scope.
- The scope this time is single-key RANGE, ordinary indexes, and basic ADD/DROP/SPLIT/MERGE of heap tables and IOTs. It does not comprehensively cover MOVE, composite partitions, compression, resuming DDL after abnormal termination, or real-database compatibility with older Oracle versions.

```shell
./gradlew :sqlapp-core-dialect-test:dockerTest --tests '*oracle.OraclePartitionMaintenanceTest' --gradle-user-home .gradle-user-home
./gradlew :sqlapp-core-dialect-test:dockerTest --tests '*oracle.OraclePartitionMaintenanceTest' -PoracleTestImage=gvenzl/oracle-free:23.26.3-slim-faststart -PoracleExpectedDialect=26ai --gradle-user-home .gradle-user-home
# After adding the 2 ADD/DROP cases, run separately.
./gradlew :sqlapp-core-dialect-test:dockerTest --tests '*oracle.OraclePartitionMaintenanceTest.*AddAndDrop*' --gradle-user-home .gradle-user-home
./gradlew :sqlapp-core-dialect-test:dockerTest --tests '*oracle.OraclePartitionMaintenanceTest.*AddAndDrop*' -PoracleTestImage=gvenzl/oracle-free:23.26.3-slim-faststart -PoracleExpectedDialect=26ai --gradle-user-home .gradle-user-home
```

## 2026-10-17: MOVE for ordinary tables and reading IOT partition tablespaces

- A non-partitioned tablespace change of an ordinary table was not reflected on the former common ALTER path. OracleAlterTableFactory converts a single tablespace change to `MOVE TABLESPACE ... UPDATE INDEXES`. The 12c Dialect cannot distinguish 12.1 from 12.2, so the target is 18c and later, where the syntax can be used safely; earlier versions, multiple changes, an empty destination, temporary tables, special indexes and ONLINE are explicitly rejected.
- Single-partition MOVE of simple RANGE/LIST ordinary tables is also supported. It shares the IOT MOVE and validation of the existing planner and handles only tablespace changes without index changes. Ordinary tables get UPDATE INDEXES, while IOTs use the native MOVE and index maintenance through logical ROWIDs as before. Ordinary tables are limited to 10g and later, and IOT partitions to 12c and later as before. HASH/composite partition MOVE is out of scope for this change.
- The real-database test confirmed that ALL_TAB_PARTITIONS.TABLESPACE_NAME is NULL for IOTs. The IOT - TOP index and ALL_IND_PARTITIONS are LEFT JOINed to the existing bulk tablePartitions.sql, reading the tablespace of the actual segment for each partition position. Only IOTs whose ordinary TABLESPACE_NAME is NULL are completed. There is no additional SELECT, and only existing catalog columns are used. The Schema XML format, public API and dependencies are not changed, but the tablespace values of IOT partitions are now more complete.
- OracleHeapMoveTest verifies quoting, the 18c/12c boundary, the 10g/old base boundary, multiple changes and rejection of special indexes, and OracleTablePartitionCompressionTest gained IOT tablespace completion and keeping existing values for ordinary tables.
- OracleTableMoveTest uses a dedicated 128 MB tablespace and the test user's quota to verify MOVE of the root and of RANGE partitions for ordinary tables and IOTs. Using model diffs from the real catalog, it checks the destination and non-target partitions, index names, tablespaces and VALID/USABLE, the data of 3 rows through the indexes, and COMPRESS 1 of the IOT. The tablespace and data files are created and dropped inside the container, and external databases and existing containers are not touched.
- On the first Oracle 23 run, the ordinary table root and compressed IOT root passed, while the ordinary table partition failed because the 10 MB test tablespace ran out of space, and the IOT partition failed because the tablespace metadata was missing. The size and quota were fixed to 128 MB, and reading was completed. After the size fix, the 2 ordinary table tests passed, also confirming that index placement is kept.
- After the fix, the 454 Oracle unit tests passed with 0 failures, errors or skips. To check the impact of the improved IOT tablespace metadata, the existing 4 ADD/DROP/SPLIT/MERGE cases were also rerun on Oracle 23, and all passed.
- After the fix, the 4 MOVE cases also passed on Oracle 23, and in the same Gradle invocation the 454 unit tests and 8 Docker tests all passed. The destinations of the whole ordinary table, an ordinary table partition, the whole compressed IOT and an IOT partition were confirmed.
- All 4 MOVE tests also passed on the pinned 26ai image `gvenzl/oracle-free:23.26.3-slim-faststart`. Data retrieval through indexes, index state and placement, IOT compression and destination tablespaces were confirmed on both versions.
- The 149 related Command tests and 1 Gradle Plugin test also passed. The existing `partitionMetadataUsesConstantQueryCounts` on Oracle 23 was also run, confirming that the related SELECTs stay constant at 8 for one table and for several tables. In the end, 454 unit tests, 150 related tests, 9 Docker tests on Oracle 23 (8 and the 1 query count test run separately) and 4 Docker tests on 26ai passed. Failures, errors and skips were 0. Test tablespaces, data files and containers were cleaned up, and there are no changes to tracked generated output or dependency versions. Shared implementation was not changed, so the full core/PostgreSQL tests and so on were not rerun.
- Specification references: [MOVE and UPDATE INDEXES in Oracle 12.2 ALTER TABLE](https://docs.oracle.com/en/database/oracle/oracle-database/12.2/sqlrf/ALTER-TABLE.html), [MOVE PARTITION and index maintenance in Oracle 10g](https://docs.oracle.com/cd/B19306_01/server.102/b14231/partiti.htm). Real databases of older Oracle versions, HASH/composite MOVE, ONLINE, individual relocation of LOBs/nested tables, and resuming after a failure partway through DDL are outside the scope of this real-database verification.

```shell
./gradlew :sqlapp-core-oracle:test --tests '*OracleHeapMoveTest' --tests '*OracleTablePartitionCompressionTest' --tests '*OracleTablePartitionMaintenanceTest' --gradle-user-home .gradle-user-home
./gradlew :sqlapp-core-oracle:test :sqlapp-core-dialect-test:dockerTest --tests '*oracle.OracleTableMoveTest' --tests '*oracle.OraclePartitionMaintenanceTest' --gradle-user-home .gradle-user-home
./gradlew :sqlapp-core-dialect-test:dockerTest --tests '*oracle.OracleTableMoveTest' -PoracleTestImage=gvenzl/oracle-free:23.26.3-slim-faststart -PoracleExpectedDialect=26ai :sqlapp-command:test --tests 'com.sqlapp.data.db.command.generator.*' --tests 'com.sqlapp.data.db.command.migration.assessment.*Oracle*' :sqlapp-gradle-plugin:test --tests 'com.sqlapp.gradle.plugins.*Oracle*' --continue --gradle-user-home .gradle-user-home
./gradlew :sqlapp-core-dialect-test:dockerTest --tests '*oracle.OracleMetadataReaderTest.partitionMetadataUsesConstantQueryCounts' --gradle-user-home .gradle-user-home
```

## 2026-10-17: real-database verification of composite partitions and reading unspecified attributes

- Added `OracleCompositePartitionTest`, which runs RANGE-HASH parent ADD/DROP, RANGE-LIST child ADD/DROP and HASH child COALESCE with diffs of models read from the real catalog. It checks the names of parents and children, local index segment names and USABLE state, the validity of global indexes and the row data through indexes. DROP removes only the added rows, and COALESCE keeps all 33 rows after confirming that the bucket to be removed has rows.
- On the first Oracle 23 run, parent ADD/DROP and COALESCE passed, but LIST child ADD failed because it was misjudged as compressed. `ALL_TAB_PARTITIONS.COMPRESSION=NONE` had been treated as enabled, so it was fixed to read only `ENABLED` as compressed.
- CREATE generation through XML was also tried, confirming that `LOGGING=NONE` of the composite parent is rejected as an invalid value. This unspecified value is now omitted at read time, while YES/NO are kept. This fix follows the meaning of unspecified attributes in [Oracle's ALL_TAB_PARTITIONS specification](https://docs.oracle.com/en/database/oracle/oracle-database/18/refrn/ALL_TAB_PARTITIONS.html).
- Even after the fix, it was confirmed that the current CREATE generation cannot keep the child `INITIAL_EXTENT` from the real catalog and rejects it. Re-creation in this case is left unsupported. The integration test verifies that generating from the model kept in XML fails explicitly and that the existing table and data are kept. It is not treated as a successful re-creation that drops the attribute.
- The changed modules are `sqlapp-core-oracle` and `sqlapp-core-dialect-test`. This applies to every Oracle version that inherits the existing base Reader. There is no change to public API, the Schema XML format, DialectResolver, metadata SQL or dependencies, and no additional SELECT or N+1. Only the representation of values read as NONE improves. Added unit regression tests for NULL/DISABLED/ENABLED, case, and NONE/YES/NO of LOGGING.
- The unit tests were run from the target classes, and then all 456 Oracle tests passed with 0 failures, errors or skips. Real databases of older Oracle versions, composite SPLIT/MERGE/MOVE, HASH parent ADD and resuming after a failure partway through DDL are outside the scope of this verification.
- The final tests passed 3 each on Oracle Free 23 and the pinned 26ai image, 6 in total. The 149 related Command tests and 1 Gradle Plugin test also passed, with 0 failures, errors or skips. The procedure is documented below and in the dialect-test README. Only dedicated containers were used, and afterwards it was confirmed that no containers were running. There was no access to external databases or production data, and no intentional change to generated output or dependency versions. Shared code was not changed, so the full core/PostgreSQL tests were not rerun.

```shell
./gradlew :sqlapp-core-oracle:test --tests '*OracleTablePartitionCompressionTest' --tests '*OracleCompositePartitionMaintenanceTest' --gradle-user-home .gradle-user-home
./gradlew :sqlapp-core-oracle:test :sqlapp-core-dialect-test:dockerTest --tests '*oracle.OracleCompositePartitionTest' --gradle-user-home .gradle-user-home
./gradlew :sqlapp-core-dialect-test:dockerTest --tests '*oracle.OracleCompositePartitionTest' -PoracleTestImage=gvenzl/oracle-free:23.26.3-slim-faststart -PoracleExpectedDialect=26ai :sqlapp-command:test --tests 'com.sqlapp.data.db.command.generator.*' --tests 'com.sqlapp.data.db.command.migration.assessment.*Oracle*' :sqlapp-gradle-plugin:test --tests 'com.sqlapp.gradle.plugins.*Oracle*' --continue --gradle-user-home .gradle-user-home
```

## 2026-10-18: re-creating composite tables from complete DDL

- Added support for the remaining case from last time: re-creating composite tables that include a child `INITIAL_EXTENT` from the real catalog. Under the [restrictions of Oracle CREATE TABLE](https://docs.oracle.com/en/database/oracle/oracle-database/19/sqlrf/CREATE-TABLE.html), arbitrary physical/STORAGE clauses cannot be given on subpartitions. Instead of dropping catalog values or generating an invalid child STORAGE clause, the path that saves and replays complete CREATE TABLE DDL, used for IOTs, is applied to composite tables too.
- In `OracleTableReader` for Oracle10g and later, IOTs and tables with subpartitions are targets of the same bulk GET_DDL query. An EXISTS condition on `ALL_PART_TABLES` is added to the existing SQL, using only columns that exist in old versions. The old base Dialect does not add the query. The Resolver and version inheritance are not changed.
- Complete DDL reuses the existing UTF-8 Base64 and model fingerprint representation and is saved in XML. Constraints contained in CREATE TABLE are kept separate from secondary indexes generated separately. Replaying a stale CREATE from a model whose structure or owner changed is rejected. The supported composite parent/child ADD/DROP and HASH child COALESCE can run through the existing dedicated ALTER paths, and after execution the metadata is read again and the latest DDL saved.
- On insufficient DBMS_METADATA privileges or access denied to the object, a warning is given, catalog reading continues and partially read DDL is not applied. Other SQL failures are still propagated. Tables without complete DDL because of insufficient privileges are limited to what structured CREATE can represent. Rejection when child storage attributes cannot be reproduced is kept.
- Added to `OracleIotDefinitionTest`: bulk reading of composite tables, XML regeneration, rejection of owner changes, discarding partial results on insufficient privileges and propagation of other errors; the old-version no-read test is also checked with composite tables. After the tests of the target classes and the maintenance planner, all 459 Oracle tests passed with 0 failures, errors or skips.
- Extended the 3 Docker maintenance cases to go through metadata → XML → DROP/re-CREATE → reloading data after each operation. Besides rows, partition names, parent/child names and USABLE state of local indexes and the validity of global indexes, it checks that the specifics and tablespace of each child match the result read again. The first 3 runs on Oracle 23 all passed.
- `OracleMetadataAuditAssertions` also checks that SELECTs including GET_DDL run once each for one table and for several tables. The related queries are 9: the former 8 catalog queries plus 1 bulk read of complete DDL, with no SELECT proportional to the number of tables.
- In the final Oracle 23 run, 6 tests passed: 4 for composite tables (3 maintenance/re-creation and privilege switching), 1 for query counts and 1 for the existing IOT/READ ONLY view re-creation. Continuing with a warning on insufficient privileges, reading after granting the catalog role, constant query counts for one and several tables, and regeneration of the existing IOT were confirmed on the real database.
- The same 6 tests all passed on the pinned 26ai image as well. The final runs on Oracle 23/26ai total 12 tests, with 0 failures, errors or skips.
- The 149 related Command tests and 1 Gradle Plugin test also passed. The final result is 459 Oracle unit tests, 150 related tests and 12 Docker tests passing. After the tests it was confirmed that no Docker containers were running. Tables and roles in the dedicated containers were cleaned up, and external databases and production data were not accessed. There are no intentional changes to generated output or dependency versions, and shared implementation was not changed, so the full core/PostgreSQL tests and so on were not rerun.
- Changes are in `sqlapp-core-oracle`, `sqlapp-core-dialect-test` and documents. There is no change to public API, configuration formats, the shared model or dependency versions. General structural changes and owner changes of composite tables with complete DDL need the latest DDL or an explicit migration plan, and arbitrary DDL is not parsed or rewritten. Real databases of older Oracle versions, composite SPLIT/MERGE/MOVE, HASH parent ADD and resuming after a failure partway through DDL are out of scope this time.

Commands run (on Windows, replace `./gradlew` with `.\gradlew.bat`):

```shell
./gradlew :sqlapp-core-oracle:test --tests '*OracleIotDefinitionTest' --tests '*OracleCompositePartitionMaintenanceTest' --gradle-user-home .gradle-user-home
./gradlew :sqlapp-core-oracle:test :sqlapp-core-dialect-test:dockerTest --tests '*oracle.OracleCompositePartitionTest' --gradle-user-home .gradle-user-home
./gradlew :sqlapp-core-dialect-test:dockerTest --tests '*oracle.OracleCompositePartitionTest' --tests '*oracle.OracleMetadataReaderTest.partitionMetadataUsesConstantQueryCounts' --tests '*oracle.OracleMetadataReaderTest.recreatesIotAndReadOnlyViewThroughMetadataXml' --gradle-user-home .gradle-user-home
./gradlew :sqlapp-core-dialect-test:dockerTest --tests '*oracle.OracleCompositePartitionTest' --tests '*oracle.OracleMetadataReaderTest.partitionMetadataUsesConstantQueryCounts' --tests '*oracle.OracleMetadataReaderTest.recreatesIotAndReadOnlyViewThroughMetadataXml' -PoracleTestImage=gvenzl/oracle-free:23.26.3-slim-faststart -PoracleExpectedDialect=26ai :sqlapp-command:test --tests 'com.sqlapp.data.db.command.generator.*' --tests 'com.sqlapp.data.db.command.migration.assessment.*Oracle*' :sqlapp-gradle-plugin:test --tests 'com.sqlapp.gradle.plugins.*Oracle*' --continue --gradle-user-home .gradle-user-home
```

## 2026-10-18: composite partition maintenance and HASH MOVE implemented together

- From Oracle's existing ALTER Table Factory, handles RANGE/LIST child SPLIT and MERGE of composite tables, RANGE/LIST/HASH child MOVE, simple HASH partition MOVE, and RANGE-HASH parent SPLIT and MERGE. Changes are limited to the Oracle module, Docker tests and documents; public API, Schema XML, configuration formats, dependencies and DialectResolver are not changed.
- For splitting and merging children, the child Schema model of the target parent is projected as simple partitions, sharing the bound preservation, LIST sets, index correspondence and invariant attribute checks of the existing `OracleLocalPartitionSplit`. Switching between PARTITION and SUBPARTITION in SQL happens at generation, and identifiers and strings are not rewritten by replacement after SQL generation. Simultaneous changes to other parents or indexes, name conflicts, mismatched local index bounds, compression, special indexes and ONLINE are rejected.
- SPLIT handles diffs that split in two, and MERGE diffs that merge two adjacent children into one. As before, a diff where an existing partition simply disappears is treated as a DROP that deletes rows. A merge states the identifier of the merge result explicitly, as in `PLOW(150), PHIGH(200) → P2(200)`, to distinguish it from a simple removal. To prevent unintended DROPs, the existing AllowDropPartition option can be disabled.
- MOVE is limited to a single tablespace change and keeps indexes with UPDATE INDEXES. Child MOVE requires the affected local index children to be explicitly USABLE. Simple HASH MOVE shares the existing RANGE/LIST MOVE checks and also works for models that keep physical attributes from the catalog.
- Parent SPLIT/MERGE handles uncompressed RANGE-HASH where the number and placement attributes of the HASH children are kept. The existing simple parent planner validates bounds and index attributes and generates native DDL, and the following PL/SQL resolves the child names Oracle assigned in bulk. The child count that changes with Oracle's defaults is checked in bulk and brought to the requested count with row-preserving HASH ADD/COALESCE. Then the table and index children are read with the same bulk SELECT, the child count and name conflicts are checked, and a two-step RENAME through temporary names is done. The required tablespaces and USABLE state are also restored. Catalog reads are 2 in total, for the parent count and the child names, with no additional SELECT per child.
- Parent maintenance returns 2 operations: the native DDL and the name restoration. Oracle DDL commits, so automatic rollback/resume is not guaranteed when names or child counts mismatch or later DDL fails. The model is validated before execution, and inconsistencies during execution fail explicitly with RAISE_APPLICATION_ERROR. After execution, the metadata is read again to keep the latest complete CREATE DDL.
- Target versions: simple HASH MOVE, RANGE-LIST child operations and RANGE-HASH parent maintenance from 10g on. RANGE-RANGE/LIST-* from 11g/11gR2 on. HASH-* was added in 12.2, but the shared 12c Dialect also represents 12.1, so it is limited to 18c and later. The old base Dialect, IOTs, compressed targets and SPLIT/MERGE of HASH children are rejected. Real databases of older Oracle versions are not verified.
- `OracleCompositeAlterTest` uses a dedicated 128 MB tablespace and runs model diffs from the real catalog in 8 cases. It checks all rows before and after SPLIT/MERGE, that MOVE targets are not empty, destination and non-target tablespaces, parent/child names of the table and local indexes, the physical specifics and compression state of children, the placement of the root index, the validity of global indexes and the USABLE state of local indexes. Parent MERGE has both an ADD case that goes from the default 1 back to 2 children and a COALESCE case that goes from the default 4 back to 2.
- In the first run of the 6 child/MOVE tests, 5 passed, and the LIST case failed on a whitespace comparison between the read value `20, 30` and the expected `20,30`. After fixing the check of numeric lists, all 6 passed on rerun. The parent case was rejected before execution because the checks could not handle uncompressed indexes being read as `compressionType=DISABLED`. DISABLED is now accepted as uncompressed, and a unit regression test for the same representation was added.
- The first run of parent SPLIT confirmed the restoration of child names and rows, but the check failed because an unspecified index parent tablespace was read as the inherited USERS. After stating the destination explicitly in the test model, a case where MERGE changed the child count following the table default revealed a mismatch in the child set. Child count adjustment by HASH ADD/COALESCE was added and rerun, and the 1 parent SPLIT/MERGE case passed. A unit test that separates observed statistics from DDL attributes was added, also confirming that the original Schema model is not changed. On the real database, statistics of parents, children and indexes are collected with DBMS_STATS after the split, before reading again and merging.
- Comparing the whole Map of physical specifics revealed a case where space is allocated to a previously unallocated child and INITIAL_EXTENT/NEXT_EXTENT become concrete for the first time. The check requires all known attributes to match and allows only extent allocation attributes that were previously unspecified to be added. New unknown attributes and changes to known compression, physical attributes or index states are not allowed.
- The final 472 Oracle unit tests passed with 0 failures, errors or skips. On Oracle 23, following a run in which the existing 4 passed, the new 8 were all rerun after the fixes and passed, confirming 12 different cases passing (not a single run of 12). Child counts of 1 and 4 were actually read from the catalog right after parent MERGE, and after ADD/COALESCE to the requested 2 it was confirmed in both cases that all 34 rows, known physical attributes, names, tablespaces and index states match.
- On the pinned 26ai image, the new 8 and existing 4 were run in the same invocation, and all 12 passed. Together, 24 different cases passed on Oracle 23 and 26ai. In the final review, a check that rejects input where the bounds of the local index parent differ from the table before generation was added, and the target classes, all 472 Oracle tests and the 149 related Command tests and 1 Gradle Plugin test were rerun and passed. This addition only validates input and does not change generated SQL. Final failures, errors and skips were 0.
- Verification used only owned disposable Docker containers. Tablespaces, data files and containers were cleaned up, and it was confirmed that no containers were running. There was no access to external databases or production data, and no intentional change to generated output or dependency versions. Shared implementation was not changed, so the full core/PostgreSQL tests were not rerun. The real-database verification scope is the basic configuration that inherits physical defaults; arbitrary individual physical attribute overrides and reconfiguring advanced templates need separate verification.
- Syntax references: [Oracle ALTER TABLE](https://docs.oracle.com/en/database/oracle/oracle-database/19/sqlrf/ALTER-TABLE.html), [Partition maintenance](https://docs.oracle.com/en/database/oracle/oracle-database/19/vldbg/maintenance-partition-tables-indexes.html). SPLIT/MERGE of other composite parent families, changing the tablespace default of composite parents together with moving all children at once, compression, ONLINE, LOB-specific placement and automatic recovery from a failure partway through are outside the scope this time.

```shell
./gradlew :sqlapp-core-oracle:test --tests '*OracleCompositePartitionMaintenanceTest' --tests '*OracleLocalPartitionSplitTest' --tests '*OracleListPartitionSplitTest' --tests '*OracleHashPartitionMaintenanceTest' --gradle-user-home .gradle-user-home
./gradlew :sqlapp-core-oracle:test :sqlapp-core-dialect-test:dockerTest --tests '*oracle.OracleCompositeAlterTest' --gradle-user-home .gradle-user-home
./gradlew :sqlapp-core-oracle:test :sqlapp-core-dialect-test:dockerTest --tests '*oracle.OracleCompositeAlterTest.parentRangeHashSplitAndMergePreserveChildNamesAndIndexes' --gradle-user-home .gradle-user-home
./gradlew :sqlapp-core-oracle:test :sqlapp-core-dialect-test:dockerTest --tests '*oracle.OracleCompositeAlterTest' --tests '*oracle.OracleCompositePartitionTest' --gradle-user-home .gradle-user-home
./gradlew :sqlapp-core-dialect-test:dockerTest --tests '*oracle.OracleCompositeAlterTest' --gradle-user-home .gradle-user-home
./gradlew :sqlapp-core-dialect-test:dockerTest --tests '*oracle.OracleCompositeAlterTest' --tests '*oracle.OracleCompositePartitionTest' -PoracleTestImage=gvenzl/oracle-free:23.26.3-slim-faststart -PoracleExpectedDialect=26ai :sqlapp-command:test --tests 'com.sqlapp.data.db.command.generator.*' --tests 'com.sqlapp.data.db.command.migration.assessment.*Oracle*' :sqlapp-gradle-plugin:test --tests 'com.sqlapp.gradle.plugins.*Oracle*' --continue --gradle-user-home .gradle-user-home
./gradlew :sqlapp-core-oracle:test --tests '*OracleCompositePartitionMaintenanceTest' --gradle-user-home .gradle-user-home
./gradlew :sqlapp-core-oracle:test :sqlapp-command:test --tests 'com.sqlapp.data.db.command.generator.*' --tests 'com.sqlapp.data.db.command.migration.assessment.*Oracle*' :sqlapp-gradle-plugin:test --tests 'com.sqlapp.gradle.plugins.*Oracle*' --continue --gradle-user-home .gradle-user-home
```

## 2026-10-18: SPLIT/MERGE of LIST-HASH parents

- Applied the existing RANGE-HASH parent planner to LIST-HASH as well. Validation and SQL generation of the parent's value set and DEFAULT use the common LIST maintenance processing, and restoring the count, attributes and names of HASH children and the Local index state uses the existing bulk catalog processing. It follows [Oracle's maintenance specification](https://docs.oracle.com/en/database/oracle/oracle-database/19/vldbg/maintenance-partition-tables-indexes.html).
- Under the existing version boundary of LIST-*, the target is Oracle11g and later, and 10g is rejected. The Resolver, public API, configuration formats, the shared Schema model and dependency versions are not changed. The changed modules are Oracle and dialect-test.
- Unit tests added splitting and merging of ordinary values and DEFAULT, no Local index, invalid value sets and the 10g/11g boundary. The Docker cases split from real metadata, collect statistics, read again and merge, verifying 34 rows of data, parent/child names, tablespaces, physical attributes and Global/Local index states. Cases where the table's default child count is lower and higher than the requested count are separated.
- The restrictions are the same as the existing RANGE-HASH path: independent changes that keep uncompressed, ordinary indexes and a fixed HASH child count and attributes. Composite parents whose children are RANGE/LIST, parent MOVE, ONLINE, advanced individual physical attributes and automatic resume after a failure partway through are not supported. The DDL is committed several times. Real databases of older Oracle versions were not verified.
- 474 Oracle unit tests, the 2 added tests on Oracle23 and all 10 tests of the maintenance class on the pinned 26ai passed, with 0 failures, errors or skips. On 26ai, the existing RANGE-HASH parent, child SPLIT/MERGE and each MOVE were also verified again. DEFAULT is verified in unit tests, and the added Docker cases use ordinary numeric LISTs. Shared core/PostgreSQL did not change, so the full tests were not rerun.
- The 149 related Command tests and 1 Gradle Plugin test also passed. The test-only tables, tablespaces and data files were dropped, and it was confirmed that no containers were running. There was no access to external databases or production data, and no intentional change to generated output or dependency versions.

```shell
./gradlew :sqlapp-core-oracle:test --tests '*OracleCompositePartitionMaintenanceTest' --gradle-user-home .gradle-user-home
./gradlew :sqlapp-core-oracle:test :sqlapp-core-dialect-test:dockerTest --tests '*OracleCompositeAlterTest.parentListHash*' --gradle-user-home .gradle-user-home
./gradlew :sqlapp-core-oracle:test :sqlapp-core-dialect-test:dockerTest --tests '*OracleCompositeAlterTest' -PoracleTestImage=gvenzl/oracle-free:23.26.3-slim-faststart -PoracleExpectedDialect=26ai --gradle-user-home .gradle-user-home
./gradlew :sqlapp-command:test --tests 'com.sqlapp.data.db.command.generator.*' --tests 'com.sqlapp.data.db.command.migration.assessment.*Oracle*' :sqlapp-gradle-plugin:test --tests 'com.sqlapp.gradle.plugins.*Oracle*' --continue --gradle-user-home .gradle-user-home
```

## 2026-10-18: MOVE of several children of the same composite parent

- Oracle forbids a direct `MOVE PARTITION` on a composite parent, and the [remedy for ORA-14257](https://docs.oracle.com/en/error-help/db/ora-14257/) is to move the children individually. The existing child MOVE by Schema diff was extended to generate `MOVE SUBPARTITION ... TABLESPACE ... UPDATE INDEXES` in child order from tablespace changes on several children of the same parent. Each child can have a different destination.
- All changes and index states are validated before the SQL list is returned. Parent attributes, bounds, child counts, names and index placement are not changed. Local children being moved must be explicitly USABLE, and the existing restrictions of ordinary indexes, no compression and no ONLINE are kept. The parent's TABLESPACE is a default attribute, so this operation does not change it automatically. Even when all children of a parent are moved, the TABLESPACE of each target child in the Schema model is set.
- No new query is added. Public API, settings, dependencies, the Resolver and inheritance by older versions are not changed. The scope is the same as the existing child MOVE, Oracle10g and later, with LIST-*/RANGE-RANGE from 11g on, and HASH-* from 18c on because the shared 12c Dialect also represents 12.1. Changes are limited to Oracle, dialect-test and documents.
- Unit tests verify 9 composite methods, separate destinations, the original being unchanged, invalid attributes/index states on the last child, mixing in parent default attributes, no Local index, options that forbid add/drop, old versions and an empty destination. Docker moves 2 children each of RANGE/LIST/HASH subpartitions with data to a dedicated tablespace and moves them back from the model read again. Each stage verifies rows, parent/child attributes, tablespaces and the placement and validity of Global/Local indexes.
- Each child MOVE commits, so rollback of the whole or automatic resume after a failure partway through is not guaranteed. Simultaneous changes to several parents, changes to parent default attributes, compression, ONLINE, individual LOB placement and SPLIT/MERGE of composite parents with RANGE/LIST children are out of scope this time.
- The 40 target unit tests and all 477 Oracle tests passed. In the first run of the added empty destination test, there was 1 error in the test premise: the original tablespace was also unspecified, so after normalizing the empty string there was no change at all. With the original tablespace set to USERS, the rerun passed. The 3 added Docker tests on Oracle23 also all passed.
- On the pinned 26ai, 6 tests passed: 3 round-trip MOVEs of several children and 3 existing single-child MOVEs. Failures, errors and skips in the final run were 0. The test-only tables, tablespaces and data files were dropped, and it was confirmed that no containers were running. There was no access to external databases or production data and no intentional change to generated output. Shared core/PostgreSQL as a whole, real databases of older Oracle versions and all other composite maintenance Docker cases were not rerun this time.
- The 149 related Command tests and 1 Gradle Plugin test also passed.

```shell
./gradlew :sqlapp-core-oracle:test --tests '*OracleCompositePartitionMaintenanceTest' --gradle-user-home .gradle-user-home
./gradlew :sqlapp-core-oracle:test :sqlapp-core-dialect-test:dockerTest --tests '*OracleCompositeAlterTest.grouped*' --gradle-user-home .gradle-user-home
./gradlew :sqlapp-core-oracle:test :sqlapp-core-dialect-test:dockerTest --tests '*OracleCompositeAlterTest.grouped*' --tests '*OracleCompositeAlterTest.*ChildMove*' -PoracleTestImage=gvenzl/oracle-free:23.26.3-slim-faststart -PoracleExpectedDialect=26ai :sqlapp-command:test --tests 'com.sqlapp.data.db.command.generator.*' --tests 'com.sqlapp.data.db.command.migration.assessment.*Oracle*' :sqlapp-gradle-plugin:test --tests 'com.sqlapp.gradle.plugins.*Oracle*' --continue --gradle-user-home .gradle-user-home
```

## 2026-10-18: restoring bounds of composite parents, compression and ONLINE maintenance

- Added SPLIT/MERGE of RANGE-RANGE/RANGE-LIST/LIST-RANGE/LIST-LIST parents. The existing parent bound and Local index checks are reused; after the native parent DDL, the children of the target parent are merged and re-split without deleting rows to restore their bounds, followed by the existing restoration of names, tablespaces and Local index states. Under the [Oracle specification](https://docs.oracle.com/en/database/oracle/oracle-database/19/sqlrf/ALTER-TABLE.html), child bounds cannot be given directly in a parent MERGE.
- This bound restoration covers a single child key, changes that keep the same child count, bounds and physical attributes, and a trailing MAXVALUE/DEFAULT. Per-child tablespaces and names can be restored. Changes to child counts or bounds, different individual physical attributes, a bounded last child and multiple child keys are rejected in advance. Even when Oracle generates a bounded last child from the template, the real catalog is examined before restoration and execution stops explicitly. The parent DDL may already have been committed, and automatic rollback is not guaranteed.
- Reading the children and checking the actual last bound use 2 set queries. Together with the existing 2 for count and name restoration, this is 4 in total regardless of the number of targets, with no SELECT per child. HIGH_VALUE is LONG, so the set of last children is read with one cursor and compared on the PL/SQL side, avoiding SQL's restrictions on LONG comparison. The existing HASH path stays at 2.
- Added specifying, keeping and removing BASIC/OLTP compression in child MOVE. Columnar compression, unknown modes and contradictory compressionType and COMPRESS_FOR are rejected. Child MOVE on 10g allows only TABLESPACE, so explicit child compression clauses are limited to 11gR2 and later in this implementation. Child MOVEs across several parents also combine the existing single-parent checks and return the SQL list after validating everything. SPLIT/MERGE of RANGE/LIST children also keeps explicit compression, but combinations with compressed table or parent default attributes or compressed Local indexes are still out of scope.
- The first 3 Docker checks of compressed MOVE found that specifying BASIC changes PCTFREE from 10 to 0. Correcting it with an individual MODIFY SUBPARTITION PCTFREE also gives ORA-14169 and is not allowed by the [actual syntax](https://docs.oracle.com/en/database/oracle/oracle-database/19/sqlqr/Subclauses.html). A dedicated temporary table also confirmed that BASIC sets 0 and that a following OLTP/NOCOMPRESS keeps 0. The comparison tests were not loosened: if PCT_FREE in the target model contradicts 0 for BASIC or the original child's value for OLTP/compression removal, it is rejected before SQL generation, showing the required value. Callers state the intended PCT_FREE explicitly when specifying compression changes. When unspecified, Oracle's setting is used. Removing compression does not necessarily return PCTFREE to the 10 it was before compression. 1 failed unit test for rejecting an empty destination was also fixed, keeping the advance validation.
- Added the Oracle-specific `OracleAlterTableFactory#setOnlinePartitionMaintenance(boolean)`. It is an additional API with default false, and shared core, TableOptions and the XML format are not changed. ONLINE is added to native MOVE/SPLIT/MERGE of heap tables on Oracle18c and later. SYS, object types/LONG, special indexes/bitmap, and multi-step parent plans that include DROP/ADD/COALESCE or the bound and child name restoration PL/SQL are rejected. The existing onlineIndex stays index-only. Specifying ONLINE does not mean no downtime, no locking or atomicity of the whole plan.
- Changes are in Oracle, dialect-test and documents. The Resolver, inheritance by older versions and dependency versions are not changed. Real databases of older versions, columnar compression, advanced individual physical attributes and LOB placement, maintenance of compressed parents, an ONLINE guarantee for whole multi-step plans and automatic resume are not verified or not supported.
- The real-database ONLINE tests verify data, attributes and index states after DDL execution. Concurrent DML load and lock wait times were not verified. The OLTP compression clause is returned as ADVANCED in the Oracle23 catalog, so the expected models in Docker use this actual representation.
- In the final unit run, 47 target tests, all 484 Oracle tests, 149 related Command tests and 1 Gradle Plugin test passed. On the pinned 26ai, all 22 tests of the maintenance class passed in one run, with 0 failures, errors or skips. On Oracle23, 9 additional cases were confirmed: the 4 composite parent methods and 2 compressed child SPLIT/MERGE cases passing, plus the 3 compressed MOVE cases passing after the fix. The 9 on 23 are the sum of successes across several runs, and the failures during the attempts (PCTFREE, invalid MODIFY, OLTP representation) were fixed as described above. The last 3 compressed MOVE tests on 23 also had 0 failures, errors or skips. In total, 31 different database/case combinations were confirmed to pass.
- The dedicated tables, tablespaces and data files and the temporary tables used for investigation were dropped, and it was confirmed that no containers were running. There was no access to external databases or production data, and no intentional change to generated output or dependency versions. Shared core/PostgreSQL as a whole and other Oracle Docker classes were not rerun this time.

```java
var factory = (OracleAlterTableFactory) dialect.createSqlFactoryRegistry().getSqlFactory(after, SqlType.ALTER);
factory.setOnlinePartitionMaintenance(true);
var operations = factory.createDiffSql(before.diff(after));
```

```shell
./gradlew :sqlapp-core-oracle:test --tests '*OracleCompositePartitionMaintenanceTest' --gradle-user-home .gradle-user-home
./gradlew :sqlapp-core-oracle:test :sqlapp-core-dialect-test:dockerTest --tests '*OracleCompositeAlterTest.*RestoresRoutingAndIndexes' --tests '*OracleCompositeAlterTest.compressedOnline*' --gradle-user-home .gradle-user-home
./gradlew :sqlapp-core-oracle:test :sqlapp-core-dialect-test:dockerTest --tests '*OracleCompositeAlterTest.compressedOnline*ChildrenMoveAndReturn' --gradle-user-home .gradle-user-home
./gradlew :sqlapp-core-oracle:test :sqlapp-core-dialect-test:dockerTest --tests '*oracle.OracleCompositeAlterTest' -PoracleTestImage=gvenzl/oracle-free:23.26.3-slim-faststart -PoracleExpectedDialect=26ai :sqlapp-command:test --tests 'com.sqlapp.data.db.command.generator.*' --tests 'com.sqlapp.data.db.command.migration.assessment.*Oracle*' :sqlapp-gradle-plugin:test --tests 'com.sqlapp.gradle.plugins.*Oracle*' --continue --gradle-user-home .gradle-user-home
```

## 2026-10-18: SPLIT of compressed parents and children with bounded last bounds

- In SPLIT of RANGE/LIST parents, Oracle inherits the bounds of RANGE/LIST children from the existing partition, so the re-merge and re-split are skipped. After the split, the children are read in bulk by name and order, and after confirming that HIGH_VALUE and the count match the requested model, the existing names, tablespaces and index states are restored. No SELECT per child is added; non-HASH SPLIT uses 3 set queries and MERGE the former 4. It follows [Oracle's inheritance specification](https://docs.oracle.com/en/database/oracle/oracle-database/19/sqlrf/ALTER-TABLE.html).
- This lets a parent SPLIT keep a single-key bounded last RANGE child or LIST children without DEFAULT. Simultaneous changes that alter bounds, duplicate LIST values, different individual physical attributes and comparison bounds over 4000 UTF-8 bytes are rejected before SQL generation. The comparison keeps the case of string literals and escapes quotes. Parent MERGE with a bounded last child is still explicitly rejected, because when Oracle generates MAXVALUE/DEFAULT the extra child cannot be removed safely.
- In SPLIT/MERGE of compressed RANGE/LIST parents, combinations where children inherit BASIC/ADVANCED (the OLTP clause) from the parent are allowed. Child count, bounds and attributes are kept, and the parent's compression clause is stated explicitly. Compression of the whole table, individual child compression that differs from the parent and compressed Local indexes are out of scope. Explicit compression clauses use the existing boundary of 11gR2 and later, and the per-method boundaries without compression and the Resolver are not changed.
- Changes are in Oracle, dialect-test and documents, with no further change to public API, configuration formats, the shared model or dependency versions. The native parent DDL and the following checks and restoration each commit, so automatic rollback or resume on a metadata mismatch or failure partway through, and an ONLINE guarantee for the whole plan, are still not provided.
- Unit tests added distinguishing SPLIT/MERGE with bounded last bounds, compression inheritance, rejection of Local compression, and quotes and long bounds. 1 earlier test that rejected parent SPLIT with bounded LIST children was updated to the new supported scope. Docker cases added 4 bounded methods and 12 methods of RANGE/LIST parent × 3 child methods × 2 compression modes, comparing SQL generation from real metadata, rows, compression, PCTFREE and tablespaces of parents and children, and Global/Local index states.
- Results: 50 target unit tests, all 487 Oracle tests, 149 Command tests and 1 Gradle Plugin test passed. All 38 tests, including the 16 added on Oracle23 and the existing 22 on the pinned 26ai, also passed, for 54 database/case combinations in total, and failures, errors and skips in the final XML were all 0. The first batch run on 23 hit an initialization error because Docker had stopped and the test bodies did not run; after starting the configured Rancher Desktop, all 16 were rerun and passed. The verification tablespaces, data files and owned containers were removed at the end, and no external or production database was connected.

```shell
./gradlew :sqlapp-core-oracle:test --tests '*OracleCompositePartitionMaintenanceTest' --gradle-user-home .gradle-user-home
./gradlew :sqlapp-core-oracle:test :sqlapp-core-dialect-test:dockerTest --tests '*OracleCompositeAlterTest.finiteParentRangeListSplit*' --tests '*OracleCompositeAlterTest.compressedParentRangeHashBasic' --gradle-user-home .gradle-user-home
./gradlew :sqlapp-core-oracle:test :sqlapp-core-dialect-test:dockerTest --tests '*OracleCompositeAlterTest.finiteParent*' --tests '*OracleCompositeAlterTest.compressedParent*' --gradle-user-home .gradle-user-home
./gradlew :sqlapp-core-oracle:test :sqlapp-core-dialect-test:dockerTest --tests '*oracle.OracleCompositeAlterTest' -PoracleTestImage=gvenzl/oracle-free:23.26.3-slim-faststart -PoracleExpectedDialect=26ai :sqlapp-command:test --tests 'com.sqlapp.data.db.command.generator.*' --tests 'com.sqlapp.data.db.command.migration.assessment.*Oracle*' :sqlapp-gradle-plugin:test --tests 'com.sqlapp.gradle.plugins.*Oracle*' --continue --gradle-user-home .gradle-user-home
```

## 2026-10-19: maintenance of composite parents with a table-level compression default

- In SPLIT/MERGE of RANGE/LIST parents, removed the blanket rejection when the table level has a compression default. The existing parent compression clause and the child attribute inheritance and bound restoration are used, maintaining without changing the table setting. It follows Oracle's [partition compression](https://docs.oracle.com/en/database/oracle/oracle-database/19/vldbg/partition-table-compression.html) and [inheritance during maintenance](https://docs.oracle.com/en/database/oracle/oracle-database/19/vldbg/maintenance-partition-tables-indexes.html).
- The scope is BASIC/ADVANCED (OLTP) where the parent and children have the same compression setting and Local indexes are uncompressed. Simultaneous changes to the table default, different compression between parent and children, compressed Local indexes and parent MERGE with a bounded last child are still rejected. The rule of 11gR2 and later for explicit compression clauses and the Resolver are not changed. Real-database verification of older versions is out of scope this time. Real-database verification used only owned disposable Docker, and the tablespaces, data files and containers were removed at the end. No external or production database was connected.
- On the reading side, fixed the point that the compression default of partitioned tables cannot be read from ALL_TABLES alone. Dedicated SQL for 11gR2 and later joins DEF_COMPRESSION/DEF_COMPRESS_FOR of ALL_PART_TABLES in bulk, taking them into compression/compressionType of Table. Non-partitioned tables use ALL_TABLES.COMPRESS_FOR, and IOTs keep the former index compression representation. See the [11gR2 catalog specification](https://docs.oracle.com/cd/E18283_01/server.112/e17110/statviews_2006.htm); the SQL of the old Readers is not changed.
- The changed modules are Oracle and dialect-test. There is no change to public API, configuration formats, the shared model or dependencies, and no additional catalog query. Because the compression mode read is now more accurate, a compressionType that did not exist before may appear in Schema XML and diffs. The existing limitation that the parent DDL and the following restoration each commit is kept. The README and this table were updated.
- Unit tests added 2 parent methods × 3 child methods × 2 compression modes, and rejection of simultaneous table setting changes and of old versions. Docker added the same 12 combinations, verifying the table's compression default, compression, PCTFREE and tablespaces of parents and children, all rows and Global/Local index states.
- Final: 490 Oracle unit tests (including 51 target maintenance tests + 2 compression metadata tests), 149 Command tests and 1 Gradle Plugin test passed. The 12 added on Oracle23 after the Reader fix, and all 50 maintenance tests on the final 26ai, also passed, confirming 62 database/case combinations. Failures, errors and skips in the final XML were 0. The first unit attempt needed fixes to the input value set of LIST and to the ResultSet mock. The initial database attempts did not read the compression default into Table, so their successes are not counted in the 62 after the fix. After the fix the compression flag and mode are verified explicitly, and synchronization of the Oracle-specific COMPRESS_FOR and XML re-creation were also confirmed in unit tests and on the final 26ai.

```shell
./gradlew :sqlapp-core-oracle:test --tests '*OracleCompositePartitionMaintenanceTest' --gradle-user-home .gradle-user-home
./gradlew :sqlapp-core-oracle:test --tests '*OracleTableCompressionMetadataTest' --tests '*OracleCompositePartitionMaintenanceTest' --gradle-user-home .gradle-user-home
./gradlew :sqlapp-core-oracle:test :sqlapp-core-dialect-test:dockerTest --tests '*OracleCompositeAlterTest.tableCompressed*' --gradle-user-home .gradle-user-home
./gradlew :sqlapp-core-oracle:test :sqlapp-core-dialect-test:dockerTest --tests '*oracle.OracleCompositeAlterTest' -PoracleTestImage=gvenzl/oracle-free:23.26.3-slim-faststart -PoracleExpectedDialect=26ai :sqlapp-command:test --tests 'com.sqlapp.data.db.command.generator.*' --tests 'com.sqlapp.data.db.command.migration.assessment.*Oracle*' :sqlapp-gradle-plugin:test --tests 'com.sqlapp.gradle.plugins.*Oracle*' --continue --gradle-user-home .gradle-user-home
```

## 2026-10-19: maintenance of parents and children with compressed Local indexes

- Relaxed the restriction that rejected compressed Local indexes in parent SPLIT/MERGE across the board, for the case where the index, parent and children inherit the same mode. Prefix compression and ADVANCED LOW/HIGH are validated by the existing OracleIndexCompression/OracleIndexPartitionCompression, keeping the existing version boundaries (LOW at 12c, HIGH at 18c). Compression overrides on parents or children and index attribute changes at the same time as maintenance are rejected. Real-database verification of older databases is not done.
- The existing Local index SPLIT check for simple partitions was aligned to the same inheritance condition and is reused from composite child SPLIT/MERGE. Child MOVE verifies the existing UPDATE INDEXES path. No catalog query is added, and parent maintenance uses the existing set reads and restoration of child counts, names, tablespaces and index states. Following [Oracle's Local index maintenance](https://docs.oracle.com/en/database/oracle/oracle-database/21/vldbg/maintenance-partition-tables-indexes.html), the index root and prefix length are kept. The Schema model itself is not rewritten.
- Only Oracle, dialect-test, the README and this table changed; public API, configuration formats and dependencies are not changed. Unit tests added 2 parent methods × 3 child methods × 3 compression modes, child SPLIT/MERGE and MOVE, bounded bounds, and rejection of old versions and mode changes. The real database added 37 cases: 18 parent methods, 6 child SPLIT/MERGE methods, 9 child MOVE methods, 2 combined with table compression and 2 bounded parent SPLIT methods, comparing the modes of root, parent and children, prefix length, rows, tablespaces and Global/Local index states after reading the compression explicitly.
- Different table compression between parent and children, arbitrary PCTFREE, individual overrides on compressed Local indexes, parent MERGE with a bounded last child, an ONLINE guarantee for the whole plan and automatic recovery are still out of scope. The limitation that several DDL statements each commit is kept.
- In the final unit run, 54 target tests, all 493 Oracle tests, 149 related Command tests and 1 Gradle Plugin test passed. The 35 added on Oracle23 and all 87 on the pinned 26ai (existing 50 + added 37) also passed, confirming 122 database/case combinations in total. The 2 combined with bounded bounds were additional checks on 26ai and are not included in the 35 on 23. Failures, errors and skips in the final XML were all 0. The verification tables, tablespaces, data files and owned containers were removed at the end, and no external or production database was connected.

```shell
./gradlew :sqlapp-core-oracle:test --tests '*OracleCompositePartitionMaintenanceTest' --gradle-user-home .gradle-user-home
./gradlew :sqlapp-core-oracle:test :sqlapp-core-dialect-test:dockerTest --tests '*OracleCompositeAlterTest.compressedLocal*' --gradle-user-home .gradle-user-home
./gradlew :sqlapp-core-oracle:test :sqlapp-core-dialect-test:dockerTest --tests '*oracle.OracleCompositeAlterTest' -PoracleTestImage=gvenzl/oracle-free:23.26.3-slim-faststart -PoracleExpectedDialect=26ai :sqlapp-command:test --tests 'com.sqlapp.data.db.command.generator.*' --tests 'com.sqlapp.data.db.command.migration.assessment.*Oracle*' :sqlapp-gradle-plugin:test --tests 'com.sqlapp.gradle.plugins.*Oracle*' --continue --gradle-user-home .gradle-user-home
```

## 2026-10-19: ADD/COALESCE with compressed Local indexes and XML re-creation

- Relaxed the restriction that rejected compressed Local indexes in composite parent and child ADD across the board, supporting the case where the added segments inherit the root compression setting. Prefix compression and ADVANCED LOW/HIGH are validated with the existing helpers. Overrides on added segments, simultaneous changes to the index root and changes to existing segments are rejected. Following [Oracle's Local index attribute inheritance](https://docs.oracle.com/en/database/oracle/oracle-database/19/vldbg/index-partitioning.html), the SQL uses the existing UPDATE INDEXES path. There is no added catalog query and no further change to public API, configuration formats or dependencies.
- Unit tests check RANGE/LIST parent × HASH/RANGE/LIST child × 3 compression modes, the corresponding child ADD, mode overrides and rejection of old versions. Parent ADD keeps the existing parents and children, and child ADD keeps the former method restriction of RANGE-*/LIST-LIST. Table and parent compression, HASH parent ADD and arbitrary physical attribute overrides are not widened this time. The version boundaries also use the former compression and per-method checks.
- The real database added 9 tests for RANGE-HASH parent ADD/DROP, RANGE-LIST child ADD/DROP and RANGE-HASH child COALESCE in the 3 compression modes, and 6 tests for LIST-HASH parent ADD/DROP and LIST-LIST child ADD/DROP. COALESCE is an additional check of the existing path. Each operation checks all rows, names, compression modes of the index root, parents and children, prefix length and the usability of Local/Global indexes, and the same state is confirmed through latest metadata → Schema XML → complete CREATE → reloading data. The changed modules are Oracle and dialect-test, and the documents are the README and this table.
- In addition, RANGE-HASH child ADD → COALESCE and RANGE-RANGE child ADD/DROP were added in 3 modes each, 6 tests, bringing the added real-database scenarios to 21. For HASH ADD, after the existing data is redistributed, new rows are added and COALESCE is run, confirming that all rows, including the added ones, are kept and can be re-created.
- Results: 55 target unit tests, all 494 Oracle tests, 149 related Command tests and 1 Gradle Plugin test passed. On Oracle23 the first 9 added, and on the pinned 26ai all 25 (existing 4 and added 21), passed, confirming 34 database/case combinations in total. The 12 added for LIST parents, HASH child ADD and RANGE child ADD were verified on 26ai and are not included in the 9 on 23. Failures, errors and skips in the final XML were all 0. This time the real database was widened only for the ADD path, and the 87 tests of the SPLIT/MERGE class in the previous section were not rerun. The verification tables and owned containers were removed, and no external or production database was connected.

```shell
./gradlew :sqlapp-core-oracle:test --tests '*OracleCompositePartitionMaintenanceTest' --gradle-user-home .gradle-user-home
./gradlew :sqlapp-core-oracle:test :sqlapp-core-dialect-test:dockerTest --tests '*OracleCompositePartitionTest.compressed*' --gradle-user-home .gradle-user-home
./gradlew :sqlapp-core-oracle:test :sqlapp-core-dialect-test:dockerTest --tests '*oracle.OracleCompositePartitionTest' -PoracleTestImage=gvenzl/oracle-free:23.26.3-slim-faststart -PoracleExpectedDialect=26ai :sqlapp-command:test --tests 'com.sqlapp.data.db.command.generator.*' --tests 'com.sqlapp.data.db.command.migration.assessment.*Oracle*' :sqlapp-gradle-plugin:test --tests 'com.sqlapp.gradle.plugins.*Oracle*' --continue --gradle-user-home .gradle-user-home
```

## 2026-10-19: ADD with table and parent compression defaults

- Removed the blanket rejection of ADD from compressed tables and parents; BASIC/ADVANCED (the OLTP clause) specified on new table parent and child models are validated and generated with the existing helpers. The method boundaries of RANGE/LIST for parent ADD and RANGE-*/LIST-LIST for child ADD are kept. Existing segments and the index root are not changed, and when the new model has compression=false, NOCOMPRESS is stated explicitly even under a compression default. It follows [Oracle's compressed partition specification](https://docs.oracle.com/en/database/oracle/oracle-database/19/vldbg/partition-table-compression.html). New PCTFREE, arbitrary physical attributes and HCC methods are not widened this time.
- On the reading side, the compression mode of parents and children, previously kept only in specifics.COMPRESS_FOR, is also set in the common compressionType. It is read only when the existing result set has a COMPRESS_FOR column, and the mode is not guessed for NONE/DISABLED or for older versions without the column. No query, column SELECT, public API or dependency is added, but compressionType of parents and children appears in Schema XML that is read, and may show as an attribute difference when compared with previously saved models. The existing compressed child MOVE test was also aligned to set the requested mode in the common field, keeping its assertions.
- Unit tests added 2 parent methods × 3 child methods × BASIC/ADVANCED, explicit NOCOMPRESS, rejection of old versions, conflicting modes and new physical attributes, and reading the mode for parents, children and old versions without the column. The real database added 16 tests: parent and each child ADD/DROP, HASH ADD → COALESCE, LIST parent and LIST-LIST child, combination with Local index compression, and NOCOMPRESS, checking all rows, compression modes of tables and indexes, existing PCTFREE, usability and XML re-creation. Changes are in Oracle, dialect-test, the README and this document.
- NOCOMPRESS generation for child ADD considers not only the parent but also the table's compression default. So that a child is not compressed differently from the requested model by depending on the table's compression default even when the parent is NONE/uncompressed, uncompressed requests are stated explicitly. This boundary is checked in unit tests and a separate real-database case.
- Results: 60 target unit tests (57 maintenance and 3 metadata), all 497 Oracle tests, 149 related Command tests and 1 Gradle Plugin test passed. Combining the 16 added on Oracle23, all 41 ADD tests and 5 existing ONLINE maintenance tests on the pinned 26ai, and 1 final boundary test for an uncompressed parent, 63 different database/case combinations passed. The 1 boundary test on 26ai was run separately after the final fix that also considers the table default, verifying a branch that does not affect the other 46. Failures, errors and skips in the final XML were 0. In the first attempt on 23, 14 tests failed because the common compressionType of parents and children was not set; the Reader was fixed and all 16 were rerun. The assertions were not loosened.
- Real databases of older Oracle versions, the whole SPLIT/MERGE class and shared core/PostgreSQL as a whole were not rerun this time. Advanced physical attribute editing, parent MERGE with a bounded last child, automatic rollback and resume of several DDL statements and an ONLINE guarantee for the whole plan are still out of scope.
- Verification used only owned disposable Docker, and removal of the verification tables and owned containers was confirmed. There was no connection to external or production databases and no intentional change to dependency versions or generated output.

```shell
./gradlew :sqlapp-core-oracle:test --tests '*OracleCompositePartitionMaintenanceTest' --tests '*OracleTableCompressionMetadataTest' --gradle-user-home .gradle-user-home
./gradlew :sqlapp-core-oracle:test :sqlapp-core-dialect-test:dockerTest --tests '*OracleCompositePartitionTest.row*' --gradle-user-home .gradle-user-home
./gradlew :sqlapp-core-oracle:test :sqlapp-core-dialect-test:dockerTest --tests '*oracle.OracleCompositePartitionTest' --tests '*OracleCompositeAlterTest.compressedOnline*' -PoracleTestImage=gvenzl/oracle-free:23.26.3-slim-faststart -PoracleExpectedDialect=26ai :sqlapp-command:test --tests 'com.sqlapp.data.db.command.generator.*' --tests 'com.sqlapp.data.db.command.migration.assessment.*Oracle*' :sqlapp-gradle-plugin:test --tests 'com.sqlapp.gradle.plugins.*Oracle*' --continue --gradle-user-home .gradle-user-home
```

Final boundary case and recheck of all Oracle unit and related tests:

```shell
./gradlew :sqlapp-core-oracle:test :sqlapp-core-dialect-test:dockerTest --tests '*OracleCompositePartitionTest.rowChildNocompressWithUncompressedParent' -PoracleTestImage=gvenzl/oracle-free:23.26.3-slim-faststart -PoracleExpectedDialect=26ai :sqlapp-command:test --tests 'com.sqlapp.data.db.command.generator.*' --tests 'com.sqlapp.data.db.command.migration.assessment.*Oracle*' :sqlapp-gradle-plugin:test --tests 'com.sqlapp.gradle.plugins.*Oracle*' --continue --gradle-user-home .gradle-user-home
```

## 2026-10-19: Child SPLIT/MERGE under compression defaults

- Removed the blanket rejection of child SPLIT/MERGE when the table or parent is compressed. The scope is existing RANGE/LIST children with BASIC/ADVANCED, and it reuses the existing Local index maintenance path that preserves bounds, compression mode, and other attributes. When the parent-child model is flattened internally, the table or parent compression default is kept, and uncompressed children get an explicit NOCOMPRESS. No table compression clause is added to Local index DDL. This follows the [Oracle ALTER TABLE specification](https://docs.oracle.com/en/database/oracle/oracle-database/19/sqlrf/ALTER-TABLE.html).
- Simultaneous changes to the parent or table, changes to a child's compression mode, SPLIT/MERGE of HASH children, and arbitrary PCTFREE are not extended. BASIC still requires an explicit PCT_FREE=0 as before, and for ADVANCED and NOCOMPRESS under a compression default, an explicit PCT_FREE is rejected when it differs from the parent's default. Version boundaries and the Resolver are unchanged, and explicit compression uses the existing 11gR2-or-later check. There are no additional changes to the public API, configuration format, metadata queries, or dependencies.
- The changed modules are Oracle and dialect-test. Unit tests were added for parent/table defaults, two child methods, two compression modes, uncompressed children, version boundaries, simultaneous changes, and inconsistent PCTFREE. Docker gained 8 combinations of the same defaults and 2 uncompressed-child cases, comparing prefix-compressed Local indexes, all rows, parent and child compression, PCTFREE, tablespaces, and index status for both SPLIT and MERGE.
- The final 58 target unit tests, all 498 Oracle tests, 149 related Command tests, and 1 Gradle Plugin test passed. On fixed 26ai, the 10 added cases and 5 existing ONLINE maintenance cases, 15 in total, passed, with 0 failures, errors, or skips. The first unit run failed 1 existing SQL comparison because NOCOMPRESS was also added to the SQL of the uncompressed path; it was fixed to be explicit only when a compression default exists. During the Docker run, the rejection of inconsistent PCTFREE was strengthened, and after adding checks that do not change the SQL, the final 58 unit tests and all 498 Oracle tests were rerun.
- Real-database verification was limited to the 15 selected cases on 26ai this time; Oracle23, older Oracle, the whole class, shared core, and all of PostgreSQL were not rerun. Dedicated tables and tablespaces were dropped in the test cleanup, and deletion of the owned container was confirmed. No external or production database was connected, and there were no intentional changes to generated artifacts or dependency versions. Automatic recovery of multiple DDL statements and an ONLINE guarantee for the whole plan, mixed compression in parent SPLIT/MERGE, and parent MERGE of a finite last partition remain out of scope.

```shell
./gradlew :sqlapp-core-oracle:test --tests '*OracleCompositePartitionMaintenanceTest' --gradle-user-home .gradle-user-home
./gradlew :sqlapp-core-oracle:test :sqlapp-core-dialect-test:dockerTest --tests '*OracleCompositeAlterTest.defaultChild*' --tests '*OracleCompositeAlterTest.compressedOnline*' -PoracleTestImage=gvenzl/oracle-free:23.26.3-slim-faststart -PoracleExpectedDialect=26ai :sqlapp-command:test --tests 'com.sqlapp.data.db.command.generator.*' --tests 'com.sqlapp.data.db.command.migration.assessment.*Oracle*' :sqlapp-gradle-plugin:test --tests 'com.sqlapp.gradle.plugins.*Oracle*' --continue --gradle-user-home .gradle-user-home
```

All Oracle unit tests after adding the final PCTFREE checks:

```shell
./gradlew :sqlapp-core-oracle:test --gradle-user-home .gradle-user-home
```

## 2026-10-19: Known PCTFREE for BASIC ADD

- Allowed specifics.PCT_FREE=0 when specified together with BASIC compression in parent and child ADD. Because the compression clause itself determines this value, no PCTFREE clause is generated. This follows [Oracle's BASIC compression defaults](https://docs.oracle.com/en/database/oracle/oracle-database/18/sqlrf/CREATE-TABLE.html). As before, non-zero values for BASIC, individual PCTFREE for ADVANCED/uncompressed, and other physical attributes are rejected.
- The minimal change is in Oracle's ADD attribute validation; the shared Schema, public API, configuration format, generated SQL, version boundaries, DialectResolver, and metadata retrieval are unchanged. The scope is the existing explicit BASIC compression on 11gR2 or later and the supported RANGE/LIST parent and RANGE-*/LIST-LIST child ADD. Oracle and dialect-test were changed, and unit tests were added for 2 parent methods × 3 child methods, individual child ADD, and invalid modes and values. The Docker BASIC ADD cases specify PCT_FREE=0 explicitly in the requested model and verify the parent and child values read back, existing attributes, data, index status, and recreation from XML.
- The 59 target unit tests, all 499 Oracle tests, 149 related Command tests, and 1 Gradle Plugin test passed. Docker ran 7 cases each on Oracle23 and fixed 26ai, 14 database-case combinations in total, all passing with 0 failures, errors, or skips. Verification used only owned disposable Docker, and deletion of the test tables and owned containers was confirmed. Older Oracle real databases, other Docker classes, shared core, and all of PostgreSQL were not rerun this time. No external or production database was connected, and there were no intentional changes to generated artifacts or dependency versions.

```shell
./gradlew :sqlapp-core-oracle:test --tests '*OracleCompositePartitionMaintenanceTest' --gradle-user-home .gradle-user-home
./gradlew :sqlapp-core-oracle:test :sqlapp-core-dialect-test:dockerTest --tests '*OracleCompositePartitionTest.row*Basic' :sqlapp-command:test --tests 'com.sqlapp.data.db.command.generator.*' --tests 'com.sqlapp.data.db.command.migration.assessment.*Oracle*' :sqlapp-gradle-plugin:test --tests 'com.sqlapp.gradle.plugins.*Oracle*' --continue --gradle-user-home .gradle-user-home
```

The same 7 cases on fixed 26ai:

```shell
./gradlew :sqlapp-core-oracle:test :sqlapp-core-dialect-test:dockerTest --tests '*OracleCompositePartitionTest.row*Basic' -PoracleTestImage=gvenzl/oracle-free:23.26.3-slim-faststart -PoracleExpectedDialect=26ai --gradle-user-home .gradle-user-home
```

## 2026-10-19: Quoted identifiers in composite maintenance

- Fixed the name-duplication and DROP-target uniqueness checks for composite partitions, which ignored case uniformly. They now share the identifier conversion used by SQL generation and set catalog matching, reflecting explicitly quoted names and the SQL Builder's quoting setting. `S11` and `"s11"` are distinguished, while `S11` and `"S11"` are treated as a collision. This follows [Oracle's identifier rules](https://docs.oracle.com/en/database/oracle/oracle-database/19/sqlrf/Database-Object-Names-and-Qualifiers.html).
- The scope is the name checks of composite parent/child ADD, child DROP, child MOVE and SPLIT/MERGE, and parent SPLIT/MERGE, plus the corresponding Local index segments. SQL syntax, version boundaries, the Resolver, the public API, the configuration format, and metadata queries are unchanged. The changes are in Oracle and dialect-test, the README, and this document, and the existing method restrictions and rejection of invalid models are kept.
- Unit tests were added for case-sensitive existing and new children, DROP, child SPLIT, parent SPLIT, rejection of quoted names that become the same database identifier, and the Builder's quoting ON/OFF. Docker gained parent ADD/DROP and child ADD/DROP using table and Local index child names that differ only in case, verifying all rows, names, index status, and recreation from Schema XML.
- The 61 target unit tests, all 501 Oracle tests, 149 Command tests, and 1 Gradle Plugin test passed. The 2 added cases each on Oracle23 and fixed 26ai, 4 database-case combinations in total, passed, and the final XML had 0 failures, errors, or skips. The first 2 Docker attempts failed in the comparison after DDL execution because the requested names containing explicit quotes differed in string form from the metadata, which returns names without quotes. The requested model was aligned to the same lowercase names as ordinary metadata and rerun with the Builder's default quoting ON. The case comparison was not relaxed.
- The test tables and owned containers have been deleted. No external or production database was connected, and there were no intentional changes to generated artifacts or dependency versions. Older Oracle real databases, other Docker classes, shared core, and all of PostgreSQL were not rerun this time. Quoted names in SPLIT/MERGE were verified by unit tests only, and the 2 Docker cases added this time are limited to ADD/DROP and XML recreation.

```shell
./gradlew :sqlapp-core-oracle:test --tests '*OracleCompositePartitionMaintenanceTest' --gradle-user-home .gradle-user-home
./gradlew :sqlapp-core-oracle:test :sqlapp-core-dialect-test:dockerTest --tests '*OracleCompositePartitionTest.quotedCase*' :sqlapp-command:test --tests 'com.sqlapp.data.db.command.generator.*' --tests 'com.sqlapp.data.db.command.migration.assessment.*Oracle*' :sqlapp-gradle-plugin:test --tests 'com.sqlapp.gradle.plugins.*Oracle*' --continue --gradle-user-home .gradle-user-home
```

The same 2 cases on fixed 26ai:

```shell
./gradlew :sqlapp-core-oracle:test :sqlapp-core-dialect-test:dockerTest --tests '*OracleCompositePartitionTest.quotedCase*' -PoracleTestImage=gvenzl/oracle-free:23.26.3-slim-faststart -PoracleExpectedDialect=26ai --gradle-user-home .gradle-user-home
```

## 2026-10-19: Added real-database verification of quoted-name SPLIT/MERGE

- Quoted-name parent and child SPLIT/MERGE, which the previous section verified only with unit tests, is now verified in Docker in combination with compressed tables and prefix-compressed Local indexes. In addition to existing parents/children `P1` and `p1`, and `S11` and `s11`, names such as `plow` and `PLOW`, and `c0` and `C0` remain distinct after the split, and names, routing, all rows, compression mode, PCTFREE, tablespaces, and index status are compared for both SPLIT and MERGE. The 3 parent methods (RANGE-HASH/RANGE-RANGE/RANGE-LIST) use BASIC, and the 2 child methods RANGE/LIST use a table default of ADVANCED.
- The changes are in dialect-test, the README, and this document. The existing maintenance test was extended, and the diagnostic query right after MERGE was changed from the fixed name P2 to a bind query that uses the parent name from the requested model. The public API, configuration format, product code, Reader, version boundaries, and dependencies are unchanged. This is not new Oracle syntax support; it verifies the previous section's quoted-identifier fix on the existing maintenance path against a real database.
- The 5 added cases each on Oracle23 and fixed 26ai, 10 database-case combinations in total, passed with 0 failures, errors, or skips. Both SPLIT and MERGE were run in each case. For the 3 parent methods, restoring from the single child right after MERGE to the 2 requested children was confirmed. The tasks for the 501 Oracle unit tests, 149 related Command tests, and 1 Gradle Plugin test were also specified, but they were UP-TO-DATE because nothing had changed and were not rerun. Existing results are not counted in the number of tests run this time.
- Dedicated tables, tablespaces, data files, and owned containers were deleted in cleanup. No external or production database was connected, and there were no intentional changes to generated artifacts or dependency versions. The real-database scope added this time is the 5 methods above; LIST parent combinations, quoted names with ONLINE and concurrent DML, older Oracle, all Docker classes, shared core, and all of PostgreSQL were not rerun. Restrictions such as automatic recovery and an ONLINE guarantee for the whole maintenance plan remain in place.

```shell
./gradlew :sqlapp-core-dialect-test:compileDockerTestJava --gradle-user-home .gradle-user-home
./gradlew :sqlapp-core-oracle:test :sqlapp-core-dialect-test:dockerTest --tests '*OracleCompositeAlterTest.quotedRouting*' :sqlapp-command:test --tests 'com.sqlapp.data.db.command.generator.*' --tests 'com.sqlapp.data.db.command.migration.assessment.*Oracle*' :sqlapp-gradle-plugin:test --tests 'com.sqlapp.gradle.plugins.*Oracle*' --continue --gradle-user-home .gradle-user-home
```

The same 5 cases on fixed 26ai:

```shell
./gradlew :sqlapp-core-oracle:test :sqlapp-core-dialect-test:dockerTest --tests '*OracleCompositeAlterTest.quotedRouting*' -PoracleTestImage=gvenzl/oracle-free:23.26.3-slim-faststart -PoracleExpectedDialect=26ai --gradle-user-home .gradle-user-home
```

## 2026-10-19: Added verification of quoted-name LIST parents and ONLINE children

- Verification combining quoted names, table compression, and prefix-compressed Local indexes was extended to SPLIT→MERGE of LIST-HASH/LIST-RANGE/LIST-LIST parents and ONLINE SPLIT→MERGE of RANGE/LIST children. Case-sensitive names, parent and child bounds, compression mode, PCTFREE, tablespaces, all rows, and Local/Global index status are compared after each operation. For ONLINE children, the ONLINE clause of the generated DDL is also verified before execution.
- The changes are in dialect-test, the README, and this document. The test's internal quoted-name mode distinguishes NONE/OFFLINE/ONLINE, and the test side also verifies that ONLINE is not specified for a parent's multi-DDL plan. The public API, configuration format, product code, Reader, version boundaries, and dependencies are unchanged. ONLINE here verifies DDL execution and the resulting state; it does not measure concurrent DML load or lock wait times.
- 5 cases each on Oracle23 and fixed 26ai, 10 database-case combinations in total, passed with 0 failures, errors, or skips. SPLIT and MERGE were run in each case, and for the 3 LIST parent methods, restoring the bounds and names from the single child right after MERGE to 2 children was confirmed. Only the added Docker cases and compilation were run this time; the existing 501 Oracle unit tests and 150 related tests were not rerun.
- The test tables, dedicated tablespaces, data files, and owned containers have been deleted. No database other than owned disposable Docker was connected, and there were no intentional changes to generated artifacts or dependency versions. Older Oracle, all Docker classes, shared core, and all of PostgreSQL were outside the scope of this verification. Restrictions such as an ONLINE guarantee and automatic recovery for whole multi-DDL plans remain in place.

```shell
./gradlew :sqlapp-core-dialect-test:compileDockerTestJava --gradle-user-home .gradle-user-home
./gradlew :sqlapp-core-dialect-test:dockerTest --tests '*OracleCompositeAlterTest.quotedList*' --tests '*OracleCompositeAlterTest.quotedOnline*' --gradle-user-home .gradle-user-home
```

The same 5 cases on fixed 26ai:

```shell
./gradlew :sqlapp-core-dialect-test:dockerTest --tests '*OracleCompositeAlterTest.quotedList*' --tests '*OracleCompositeAlterTest.quotedOnline*' -PoracleTestImage=gvenzl/oracle-free:23.26.3-slim-faststart -PoracleExpectedDialect=26ai --gradle-user-home .gradle-user-home
```

## 2026-10-19: RANGE misdetection of MAXVALUE in strings

- Fixed RANGE maintenance treating a bound as infinite merely because the bound string contained the substring MAXVALUE. Only a standalone MAXVALUE token is now detected, excluding the string `'MAXVALUE'`, the content of alternative quoting, comments, quoted identifiers, and parts of other identifiers. Following the [Oracle literal specification](https://docs.oracle.com/en/database/oracle/oracle-database/19/sqlrf/Literals.html), ordinary quote escaping and q/nq alternative quoting are handled. Block and line comments are also handled, and unclosed quotes and block comments are rejected before SQL generation. It does not evaluate bound expressions, check their order, or validate full SQL syntax.
- The changes are the finite-bound checks in Oracle for simple table/IOT ADD, IOT SPLIT/MERGE, and composite parent/child ADD. They use the existing Factory, Schema model, and SQL generation; the public API, configuration format, Reader, queries, dependencies, DialectResolver, and per-method version boundaries are unchanged. This fixes false rejections on each supported Oracle version and adds no new DDL syntax.
- Unit tests were added for ordinary and national character strings, alternative quoting, comments, infinite bounds with multiple keys, unclosed constructs, and regressions for simple/IOT/composite ADD and IOT SPLIT. Docker confirms on 3 paths (simple table, RANGE-HASH composite parent, and RANGE-RANGE child) that ADD can run even when the last existing bound is `'MAXVALUE'`, and that rows with that string itself and a following value can be inserted and all 4 rows and the bounds read back.
- The final 86 target unit tests, all 507 Oracle tests, 149 Command tests, and 1 Gradle Plugin test passed. The 3 cases each on Oracle23 and fixed 26ai, 6 database-case combinations in total, also passed with 0 failures, errors, or skips. After 23, the Unicode delimiters of alternative quoting were strengthened, and the final unit tests, all Oracle tests, related tests, and 26ai were rerun. Older Oracle, a real database for IOTs with string bounds like this one, other Docker classes, shared core, and all of PostgreSQL were not rerun this time.
- The test tables and owned containers have been deleted. Only owned disposable Docker was used, with no connection to external or production databases and no intentional changes to generated artifacts or dependency versions.

```shell
./gradlew :sqlapp-core-oracle:test --tests '*OracleRangePartitionBoundTest' --tests '*OracleTablePartitionMaintenanceTest' --tests '*OracleCompositePartitionMaintenanceTest' --gradle-user-home .gradle-user-home
./gradlew :sqlapp-core-oracle:test :sqlapp-core-dialect-test:dockerTest --tests '*OracleCompositePartitionTest.finiteMaxvalueText*' :sqlapp-command:test --tests 'com.sqlapp.data.db.command.generator.*' --tests 'com.sqlapp.data.db.command.migration.assessment.*Oracle*' :sqlapp-gradle-plugin:test --tests 'com.sqlapp.gradle.plugins.*Oracle*' --continue --gradle-user-home .gradle-user-home
```

Fixed 26ai and the final regression:

```shell
./gradlew :sqlapp-core-oracle:test :sqlapp-core-dialect-test:dockerTest --tests '*OracleCompositePartitionTest.finiteMaxvalueText*' -PoracleTestImage=gvenzl/oracle-free:23.26.3-slim-faststart -PoracleExpectedDialect=26ai :sqlapp-command:test --tests 'com.sqlapp.data.db.command.generator.*' --tests 'com.sqlapp.data.db.command.migration.assessment.*Oracle*' :sqlapp-gradle-plugin:test --tests 'com.sqlapp.gradle.plugins.*Oracle*' --continue --gradle-user-home .gradle-user-home
```

## 2026-10-19: Real-database verification of finite string bounds on IOTs

- The IOT string MAXVALUE bound, which the previous section verified only with unit tests, was added to a real-database case for an IOT with a Local secondary index. ADD→DROP adds a partition after the existing finite bound `'MAXVALUE'` and inserts the string MAXVALUE and a following value. After DROP, only the rows in the added partition are confirmed to be deleted. SPLIT→MERGE uses `'MAXVALUE'` as the split point and keeps all 4 rows.
- After each operation, the keys and values of all rows, the bounds, the segment names and USABLE status of the Local secondary index, IOT_TYPE, the enabled state of the primary key, and the status of the root index are checked. The changes are in dialect-test, the README, and this document; the public API, configuration format, product code, Reader, version boundaries, and dependencies are unchanged.
- 2 cases each on Oracle23 and fixed 26ai, 4 database-case combinations in total, passed, and the final XML had 0 failures, errors, or skips. The first attempt on 26ai failed to connect to the Docker backend with a Hyper-V socket timeout, and the tests themselves did not run. After confirming read-only that Docker was running again, the same 2 cases were rerun without configuration changes or restarts and passed. The initialization failure is not counted as a success.
- The test tables and owned containers have been deleted. Only the added Docker cases and compilation were run this time; the existing 507 Oracle unit tests and 150 related tests, other Docker classes, and older Oracle were not rerun. No external or production database was connected, and there were no intentional changes to generated artifacts or dependency versions.

```shell
./gradlew :sqlapp-core-dialect-test:compileDockerTestJava --gradle-user-home .gradle-user-home
./gradlew :sqlapp-core-dialect-test:dockerTest --tests '*OraclePartitionMaintenanceTest.finiteTextIot*' --gradle-user-home .gradle-user-home
```

The same 2 cases on fixed 26ai:

```shell
./gradlew :sqlapp-core-dialect-test:dockerTest --tests '*OraclePartitionMaintenanceTest.finiteTextIot*' -PoracleTestImage=gvenzl/oracle-free:23.26.3-slim-faststart -PoracleExpectedDialect=26ai --gradle-user-home .gradle-user-home
```

## 2026-10-19: Trailing MAXVALUE in multi-column RANGE

- Further fixed the token check from the previous section so that a bound whose leading key is finite and whose following key is MAXVALUE is treated as finite. For example, ADD after `(10, MAXVALUE)` and SPLIT at that bound are no longer rejected outright. On the other hand, `(MAXVALUE, 0)` and `(MAXVALUE, MAXVALUE)` are infinite bounds as a whole, so the rejection due to a leading MAXVALUE is kept. This follows [Oracle's multi-column RANGE rules](https://docs.oracle.com/database/121/VLDBG/GUID-814DE2FF-7147-42DE-9CAF-5E019BAB8C18.htm). The exclusion of strings, alternative quoting, and comments, and the check for unclosed constructs, are kept. Bound expressions are not evaluated and their order is not inferred.
- The changes are in Oracle's common bound check and its callers in simple/IOT/composite ADD and IOT SPLIT/MERGE. The split point of the Local index SPLIT reused by simple and composite maintenance was aligned to the same check, rejecting a leading MAXVALUE even with whitespace or comments. The public API, configuration format, Reader, queries, dependencies, Resolver, and the version boundaries of each maintenance method are unchanged. The routing-restoration restriction for parent SPLIT/MERGE with multiple child keys is not extended.
- Unit tests were added for simple/IOT/composite ADD with 2-column keys, SPLIT/MERGE with IOTs and Local indexes, and rejection of a leading MAXVALUE. Docker checks bounds and data containing a trailing MAXVALUE in 5 cases: ADD for a simple table, composite parent, and composite child, and IOT ADD/DROP and SPLIT/MERGE. It also verifies that rows whose leading key equals the bound value stay in the existing partition and only following leading-key values go into the added partition. For IOT DROP, rows that were inserted later but went into the existing partition are kept.
- The 98 target unit tests, all 510 Oracle tests, 149 Command tests, 1 Gradle Plugin test, and the 5 added cases on fixed 26ai passed, and the final XML had 0 failures, errors, or skips. In the first unit run, the IOT helper function returned the split's right bound to the single value 200, so 1 test failed; the right bound was also aligned to 200, MAXVALUE and the 98 target tests were rerun. The upper-bound preservation check is kept.
- The real database this time was limited to the 5 cases on fixed 26ai; Oracle23, older Oracle, other Docker classes, shared core, and all of PostgreSQL were not rerun. The test tables and owned containers have been deleted. No external or production database was connected, and there were no intentional changes to generated artifacts or dependency versions.

```shell
./gradlew :sqlapp-core-oracle:test --tests '*OracleRangePartitionBoundTest' --tests '*OracleTablePartitionMaintenanceTest' --tests '*OracleCompositePartitionMaintenanceTest' --tests '*OracleLocalPartitionSplitTest' --gradle-user-home .gradle-user-home
./gradlew :sqlapp-core-dialect-test:compileDockerTestJava --gradle-user-home .gradle-user-home
./gradlew :sqlapp-core-oracle:test :sqlapp-core-dialect-test:dockerTest --tests '*OracleCompositePartitionTest.finiteTuple*' --tests '*OraclePartitionMaintenanceTest.finiteTuple*' -PoracleTestImage=gvenzl/oracle-free:23.26.3-slim-faststart -PoracleExpectedDialect=26ai :sqlapp-command:test --tests 'com.sqlapp.data.db.command.generator.*' --tests 'com.sqlapp.data.db.command.migration.assessment.*Oracle*' :sqlapp-gradle-plugin:test --tests 'com.sqlapp.gradle.plugins.*Oracle*' --continue --gradle-user-home .gradle-user-home
```

## 2026-10-19: Additional Oracle23 verification of multi-column RANGE

- The 5 cases that the previous section limited to fixed 26ai were also run on owned disposable Oracle23 Docker. The scope is simple table, composite parent, and composite child ADD with a trailing MAXVALUE key, and ADD/DROP and SPLIT/MERGE of an IOT with a Local secondary index. The same assertions as in the previous section compared rows, bounds, index status, and where rows equal to the finite leading key were stored.
- No additional implementation was done; product code, test code, the public API, configuration format, Reader, version boundaries, and dependencies are unchanged. The restrictions that still remain were organized at the top of the document so that they can be distinguished from past records of unsupported items.
- The 5 cases on Oracle23 passed with 0 failures, errors, or skips. Together with the 5 cases that passed on fixed 26ai in the previous section, 10 distinct database-case combinations were confirmed. Only the 5 cases on 23 were run this time; the existing 510 unit tests and 150 related tests, other Docker classes, and older Oracle were not rerun. The test tables and owned containers have been deleted, with no connection to external or production databases and no intentional changes to generated artifacts or dependency versions.

```shell
./gradlew :sqlapp-core-dialect-test:dockerTest --tests '*OracleCompositePartitionTest.finiteTuple*' --tests '*OraclePartitionMaintenanceTest.finiteTuple*' --gradle-user-home .gradle-user-home
```

## 2026-11-14: Fixes to Dialect configuration values

Fixed configuration values, found in a review of the Dialect classes (`Oracle` to `Oracle26ai`, `DialectHolder`, `OracleDialectResolver`), that generated incorrect SQL.

- The default value literal for the DATE type was the base class's `CURRENT_DATETIME` (which does not exist in Oracle) and was used in INSERT/UPDATE of created_at/updated_at columns. `getCurrentDateTimeFunction()` is now `CURRENT_DATE`, and `getCurrentDateFunction()` is `TRUNC(CURRENT_DATE)`. Like `CURRENT_TIMESTAMP` for TIMESTAMP, these are based on the session time zone.
- Fixed the default value literal `NEW_GUID()` for UUID (RAW(16)) to `SYS_GUID()`.
- From 11g, virtual columns were read as formulas and CREATE was generated, but because `supportsColumnFormula()` was false, the expression was output as a value in INSERT/UPDATE/MERGE (ORA-54013). It is now true from 11g, and the parent class of `Oracle11gR2` was fixed from `Oracle10g` to `Oracle11g`. Accordingly, the duplicated check `instanceof Oracle11g || instanceof Oracle11gR2` was cleaned up. 10g and earlier remain false.
- The common `AbstractMergeFactory` now excludes computed columns from the USING columns. Previously, columns whose value definition was null were also output.
- Oracle cannot use `AS` for table aliases, but `AS` was added to `_target_`/`_source_` in MERGE. `AbstractMergeTableFactory` now follows `supportsTableNameAlias()`. Oracle is the only Dialect whose `supportsTableNameAlias()` is false.
- In 23ai/26ai, `getSelectDummyTableName()` is null, so `INSERT_SELECT_NOT_EXISTS` produced `FROM WHERE NOT EXISTS`. The common Factory omits the FROM clause when there is no dummy table (23ai allows WHERE in a SELECT without FROM). The SELECT side of MERGE likewise no longer outputs null.
- VARCHAR2(32767), re-registered from 12c, had no BYTE/CHAR semantics specified, so the semantics were lost for the representative VARCHAR type.
- `matchDataTypeName` always returned true. It now additionally matches only type names ending in 2, such as VARCHAR2/NVARCHAR2.
- `getTemporaryTableName` ignored the schema qualification argument. With the default `decorateSchemaName=true`, the output does not change.
- Added Oracle-managed users from 12c (AUDSYS, XDB, WMSYS, GSMADMIN_INTERNAL, etc.) to the system schemas, and the array is returned as a copy.
- Removed redundant `hashCode`/`equals` overrides and the duplicated 9/8 branches in `OracleDialectResolver`. Equality is still per class, and behavior does not change.

## 2026-11-15: Switching MAX_STRING_SIZE

From 12c, the maximum length of VARCHAR2/NVARCHAR2/RAW is determined by `MAX_STRING_SIZE` (STANDARD: 4000/4000/2000 bytes, EXTENDED: 32767 bytes). Previously EXTENDED was always assumed from 12c; this was changed as follows.

- Added `OracleMaxStringSize` (STANDARD/EXTENDED), which can be read with `Oracle#getMaxStringSize()`. The default `DialectHolder.oracle12cDialect` to `oracle26aiDialect` are STANDARD, and `oracle12cExtendedDialect` to `oracle26aiExtendedDialect` are EXTENDED. Switch with `Oracle#withMaxStringSize` or `DialectHolder.getDialect(dialect, size)`. Dialects of the same version with different MAX_STRING_SIZE are not `equals`. Specifying EXTENDED on 11gR2 or earlier is an error.
- When determining from a connection, `OracleDialectResolver` runs `SELECT CAST(NULL AS VARCHAR2(32767)) FROM DUAL`; success means EXTENDED, and ORA-00910 means STANDARD. No privileges are needed. The result is cached in the JVM per JDBC URL. Any other error fails with a message suggesting that the value be specified with a Dialect option.
- Without a connection (SQL generation from Schema XML, or resolution from product name and version), STANDARD is used.
- The Dialect option `oracle.maxStringSize` can override the detected result. As a common mechanism, `SqlappDataSource#setDialectOptions`, `AbstractConnection#getDialectOptions`, `DialectResolver#getDialect(DatabaseMetaData, Map)`, and `ProductNameDialectResolver#applyDialectOptions` were added. Options that cannot be used with the connected database and invalid values are errors.
- In the Gradle plugin, specify `dataSource { dialectOptions.put('oracle.maxStringSize', 'STANDARD') }`; in configuration files, specify `dialect.oracle.maxStringSize` (nested under `dialect:` in YAML). It is retrieved with `DataSourceConfigFiles#dialectOptions` and is not treated as a HikariCP setting. The desktop app passes `dialect.*` from the loaded configuration file to the connection (`PlanningJdbc`; the connection is wrapped in `SqlappConnection` only when options exist).
- Commands that generate SQL without a connection (`GenerateSimpleSqlCommand`, `GenerateDiffSqlCommand`, `GenerateLegacyRdbLoaderCommand`) receive options through `DialectOptionsProperty` and apply them with `DialectResolver#applyDialectOptions` to the Dialect obtained from the Schema XML product information or the product name. In Gradle, use `dialectOptions` on the `generateSql`, `generateDiffSql`, and `generateLegacyRdbLoader` tasks.
- `AbstractStatement#getConnection()` now returns the wrapped Connection. As a result, Dialect options are not lost even for a Connection obtained from a Statement.

Added the unit test `OracleDialectCorrectnessTest` (12 tests) and confirmed that 10 of them fail with the code before the fix. The expected values in `OracleMergeFactoryTest` were updated to aliases without `AS`. The unit tests of sqlapp-core and all `sqlapp-core-*` modules were run, and the only failures were 2 that already failed before the fix: `PostgresAlterTableSqlFactoryTest.testRenameTable` and `SpannerLengthMigrationTest.rejectsArraysKeysAndMixedTypeChanges`. Not verified on a real database.
