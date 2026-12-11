# Db2 LUW metadata and DDL recreation history

[Db2 LUW metadata and DDL recreation](db2-dialect-parity.md)

Dated implementation and verification records moved from [Db2 LUW metadata and DDL recreation](db2-dialect-parity.md)
on 2026-12-11, kept in their original order. Each entry describes the state
when it was recorded; later entries or the main page can supersede it.

## Continuation records

Cross-schema modeled type prerequisites (LUW 11.1+, continuation 2026-10-27):
Catalog creation now orders its Schema objects by canonical type references.
Named ROW fields, array element types and strong cursor targets establish
prerequisite schemas; module-qualified cursor targets include the module's schema.
The existing per-Schema Type/Domain order is then reused without duplicating
type generation. Original Catalog/Schema collections remain unchanged.

This supports an acyclic order of whole schemas. A cycle between schemas is
rejected with an explicit request for an interleaved creation plan, even when
the individual types could be created by interleaving two schemas. References
outside the supplied Catalog still require existing objects. Opaque complete
definitions retain their existing caller-order contract; their supplemental
dependency fields are ignored. Unrelated schemas preserve input order.
This is a type-prerequisite plan, not a general parser/planner for routine bodies,
tables, aliases or reverse module/global dependencies.

The modern Catalog factory applies this ordering only for LUW 11.1+ dialects.
No public API, model format, metadata reader, query count or module dependency
was changed. The live fixture reuses the existing mixed-type verification with
the module/distinct/base ROW in one schema and arrays/nested ROW/cursors/function
in another. It reads each requested schema, passes the consumer schema first,
recreates the Catalog, rereads cursor qualification and executes the function.
Unit tests cover XML, exact quoted-name identities, cycles, full-definition
precedence, external prerequisites and unchanged model collection order.

Type cycles are validated separately across the supplied type set before the
whole-schema sort, so their error differs from an acyclic type graph requiring
schema interleaving. The initial unit test assumed a particular uppercase-schema
quoting style; its expected schema statements were corrected to use the existing
Schema factory output. The final test suite also covers the distinct cycle cases.

Java 25 validation: 345 unit tests and fourteen real tests passed (seven each on
disposable 11.5.8.0 and 12.1.5.0), with zero failures/errors/skips. Command:

```powershell
./gradlew.bat :sqlapp-core-db2:test :sqlapp-core-dialect-test:dockerTest --tests 'com.sqlapp.data.db.dialect.test.db2.Db2MetadataReaderTest' --tests 'com.sqlapp.data.db.dialect.test.db2.Db2_1150MetadataReaderTest' -PtestcontainersReuse=true --console=plain
```

No production or external database was accessed. Owned test containers were
removed after verification; generated files were not manually edited.

Mixed global type dependencies and module-row cursors (LUW 11.1+, continuation
verified 2026-10-27): global ROW fields now retain resolved named types, and native
arrays may use a resolved global named element type. A global strong cursor can
qualify its row target with schema, module and type names. Each component is
quoted independently, retaining dots and escaped quotes inside identifiers.

Db2CreateSchemaFactory now composes Type and Domain creation through one local
dependency order instead of generating the two collections independently. The
same order is used for direct Type/Domain collections and Schema creation inside
Catalog creation. It covers named ROW fields, array element types and named
cursor targets. Objects without a dependency keep their relative order; no model
collection is mutated. Duplicate identities and cycles are rejected before any
plan is returned. Complete definitions remain authoritative over supplemental
fields, with their opaque dependencies requiring an explicit caller order.

Scope is the supplied type set within one Schema (or an explicit direct
collection). References outside that set must already exist; this is not a
cross-schema Catalog dependency planner. Modules still precede the global type
group, so a cursor may use an already-published module ROW type. Module members
that need global type prerequisites continue to require complete parent DDL;
the global renderer expansion does not silently enable that reverse dependency.
Structured types, global ROW fields referring to module types, and ambiguous or
anchored cursor targets remain outside this modeled recreation path.

The new real-database fixture creates a strong distinct type, a ROW using it,
an array of that ROW, a ROW containing the array, ordinary and module-targeted
strong cursors, and a function that uses the distinct/ROW types. It reads Schema
metadata, preserves it through XML, reverses the type collections, and recreates
the whole Catalog before executing the function and rereading type metadata.
The initial fixture attempted a cursor over a ROW containing an array; both
servers reject that target (SQL0206). It was changed to a legal ROW target.
The strong distinct cast in the fixture also required schema qualification to
avoid the native INTEGER overload ambiguity (SQL0245). These fixture failures
were resolved rather than skipped. An initial compile error using the collection's
protected parent accessor was corrected to its existing public getSchema API.

No public Java signatures, XML formats, dependencies, metadata SELECTs, historical
reader resources or dialect resolution were changed by this continuation. Core
code and generated files were not manually edited.

Final validation on Java 25: 343 Db2 unit tests and twelve real tests passed with
zero failures/errors/skips (six each on disposable 11.5.8.0 and 12.1.5.0).
The earlier targeted fixture failures described above were resolved; the full
combined run then passed:

```powershell
./gradlew.bat :sqlapp-core-db2:test :sqlapp-core-dialect-test:dockerTest --tests 'com.sqlapp.data.db.dialect.test.db2.Db2MetadataReaderTest' --tests 'com.sqlapp.data.db.dialect.test.db2.Db2_1150MetadataReaderTest' -PtestcontainersReuse=true --console=plain
```

No external or production database was accessed. The two owned containers and
the temporary native-catalog probe objects were removed after verification.

Independent module declarations before routine-dependent defaults (LUW 11.1+,
executed 2026-10-26): the existing module-member query now aggregates
SYSCAT.ROUTINEPARMS to retain optional ROUTINE_DECLARATION_INDEPENDENT evidence.
Only signatures with the complete argument count, built-in SYSIBM types and no
parameter defaults, locator/reference/scope/transform/cast dependencies or custom
collations qualify; functions also require result metadata. Generated type-cast
routines do not receive the new attribute. The source scanner additionally
refuses ANCHOR and DEFAULT in the signature, since resolved catalog types alone
cannot prove those declarations independent. See IBM's
[ROUTINEPARMS catalog](https://www.ibm.com/docs/en/db2/11.1.0?topic=views-syscatroutineparms).

Proven public SQL routine declarations precede the ordinary member sequence;
their bodies retain the existing second phase and original creation context.
Other declarations retain their original positions. This lets a variable default
refer to routines whose prototype existed before the variable but whose catalog
CREATE_TIME was updated when the implementation was installed. The snapshot
member order is not rewritten, and every definition is validated before a SQL
plan is returned. A later routine without proven independent declaration still
keeps the conservative full-parent-DDL gate for a non-literal earlier default.
This is not yet a general module dependency-graph planner.

The evidence uses a grouped join in the existing member SELECT: metadata remains
two queries per requested module set, plus the existing single bulk row-field
query when needed. Public Java signatures and snapshot format version are
unchanged. Older XML without the optional evidence retains its conservative
ordering behavior. Historical dialect resources and resolver selection are
unchanged; older-server live validation remains open.

The disposable 11.5.8.0 and 12.1.5.0 fixture now creates RD DEFAULT RF(4) between
the recursive function prototypes and implementations. It asserts the resulting
catalog timestamp inversion and signature evidence, then verifies XML/read/drop/
recreate and the default value. Additional module routines use a row-type argument,
a parameter DEFAULT and an anchored parameter, checking that these declarations
remain after their prerequisites; the anchored function is also called after
recreation. Unit tests cover XML preservation, absent/false/malformed evidence,
anchored/defaulted source checks and the unchanged two-query reader count.

Java 25 validation: 336 unit tests and ten real tests passed with zero failures,
errors or skips. Commands:

```powershell
./gradlew.bat :sqlapp-core-db2:test --console=plain
./gradlew.bat :sqlapp-core-dialect-test:dockerTest --tests 'com.sqlapp.data.db.dialect.test.db2.Db2MetadataReaderTest' --tests 'com.sqlapp.data.db.dialect.test.db2.Db2_1150MetadataReaderTest' -PtestcontainersReuse=true --console=plain
```

No production or external database was accessed; owned verification containers
were removed after the run. No generated files were intentionally edited.

Module default/order and procedure-option continuation (LUW 11.1+, executed 2026-10-26):
the conservative default-order gate now distinguishes literal-only expressions
from possible object references. Numeric/string/boolean/NULL literals and their
arithmetic grouping have no routine or variable dependencies, so they can precede
implemented published routines. Quoted identifiers, function calls, variables,
subqueries and unrecognized forms still require the existing dependency evidence
or complete parent DDL. The classifier does not evaluate or rewrite expressions;
SQL tokenization preserves quoted strings and nested comments. A dot is only
accepted within a number, so qualified keyword names cannot pass as literals.

Published procedure declarations now retain DYNAMIC RESULT SETS (0..32767),
CALLED ON NULL INPUT and COMMIT ON RETURN YES/NO. Staging recognizes the latter
as a header clause, not a RETURN body. Function prototypes reject procedure-only
clauses. Body text, per-phase creation context, member snapshots and public API
formats are unchanged. No additional catalog queries or dependencies were added,
and historical dialect selection is unchanged. These clauses follow the native
[Db2 SQL procedure syntax](https://www.ibm.com/docs/en/db2/12.1.x?topic=statements-create-procedure-sql).

The live module fixture adds an early literal default and both unimplemented and
implemented public procedures with these clauses. XML/read/drop/recreate is
followed by checking the default value and calling the recreated OUT-parameter
procedure. Broader prototype clauses, routine-dependent defaults before updated
routine timestamps, PL/SQL modules and older-server validation remain open.
Default-expression wrapping also places its closing parenthesis on a new line
when the source may contain a line comment, preserving commented expressions.

Validation used the combined Java 25 command below: 334 DB2 unit tests and ten
real tests (five each on disposable 11.5.8.0 and 12.1.5.0) passed with zero
failures/errors/skips. The fixture checks the early default value and the public
procedure's OUT value after recreation. No external or production database was
used; the two owned containers were removed after verification.

Module routine declarations and cycles (LUW 11.1+, executed 2026-10-26):
published SQL function/procedure prototypes with an explicit SPECIFIC identity
can now be replayed with or without LANGUAGE SQL. The implementation flag must
agree with the declaration: bodies, external/wrapped implementations, duplicate
language clauses and additional statements are rejected in prototype metadata.
Supported declarations retain determinism, NO EXTERNAL ACTION and SQL-data-access
characteristics after SPECIFIC/LANGUAGE SQL. Broader prototype options and PL/SQL
packages remain full-definition cases.

Implemented published routines are recreated in two phases. Declarations retain
their original member positions and visibility; bodies follow all declarations
using ALTER MODULE ADD. Private routine bodies are deferred without publishing
them. Each phase restores its original schema and SQL path through the shared
routine renderer. Body text/options are not rewritten; only the identifying
PUBLISH keyword changes to ADD for implementation. Original snapshot metadata
is unchanged, and no extra metadata SELECTs were introduced.

Native catalog probing confirmed that implementing a prototype replaces its
CREATE_TIME. A non-NULL variable default preceding an implemented published
routine therefore has no proven original declaration order. Such snapshots
explicitly require complete parent DDL before any operations are returned;
even a constant default in that position is conservatively refused. This remains
a dependency-planning limitation rather than an inferred recreation order.

The live DEFAULT case also exposed catalog expression text without outer
parentheses. The shared Db2 variable factory now wraps non-NULL DEFAULT/CONSTANT
expressions, for both global and module variables. Explicit NULL stays unchanged
for array/row compatibility; full native definitions remain authoritative.

The disposable 11.5.8.0 and 12.1.5.0 fixtures now include unimplemented function
and procedure declarations and two mutually recursive functions. They verify
XML/read/drop/recreate, preserved unimplemented flags and actual recursive
execution. A variable default referencing the deterministic recursive function
also verifies that declaration characteristics survive and its value can be
initialized after all bodies are installed. The replay strategy follows IBM's
[ALTER MODULE rules](https://www.ibm.com/docs/en/db2/11.5.x?topic=statements-alter-module).
Unit coverage also checks declaration ordering, private visibility, original
creation context and quoted/default text containing SQL keywords. Public Java
APIs and snapshot formats are unchanged by this continuation. Historical dialect
resolution and catalog queries are unchanged; real older-server runs remain open.

Validation command (Java 25):

```powershell
./gradlew.bat :sqlapp-core-db2:test :sqlapp-core-dialect-test:dockerTest --tests 'com.sqlapp.data.db.dialect.test.db2.Db2MetadataReaderTest' --tests 'com.sqlapp.data.db.dialect.test.db2.Db2_1150MetadataReaderTest' -PtestcontainersReuse=true --console=plain
```

Result: 331 DB2 unit tests and ten real tests passed (five on each version), with
zero failures/errors/skips. An initial unit assertion incorrectly expected a
trailing declaration comment to be stripped; it was corrected to check that
the original text is preserved. The extra DEFAULT fixture initially used an
unparenthesized expression and then a function without the required determinism/
external-action characteristics; those fixture definitions were corrected and
the generated expression-parentheses defect and unprovable declaration order
were handled before the final full
suites were rerun. No production or external database was used.

Java 25 / real-database continuation (LUW 11.1+, executed 2026-10-26):
the common and dialect-test projects both target Java 25, and the repository
instructions/primary build documentation now reflect that baseline. No temporary
Java 21 overrides were used for the final run. Public Java signatures remain
compatible apart from additive hooks/helpers, but the runtime/bytecode baseline
is now Java 25 as requested.

Weak cursors and strong cursors based on a named row type are read from a
set-based DATATYPEDEP/DATATYPES aggregate in the existing type/member query.
Exactly one dependency resolving to a row type proves a named strong target;
no dependencies represents a weak cursor. Other dependency shapes are retained
as unsupported rather than inferred. Global row types precede cursor types in
Schema/collection creation. Module strong cursors require an earlier published
row type in that module; cursor variables use the same native variable renderer.
Anchored/ambiguous cursor targets and global cursors targeting module rows still
require complete native definitions and an explicit dependency plan. The added
catalog SQL stays in the modern reader resources; historical resources remain
separate.

Generated module cast functions are associated with supported types using
USERDEFINED=N, ORIGIN=S, one parameter, matching visibility and the forward or
reverse built-in/user-defined type signature. They stay in the immutable member
inventory and header count, but are recreated automatically by type DDL and are
excluded from creation-time tie checks. Unproven/generated signatures, comments
and unknown attributes fail explicitly. Native CHAR padding in module attributes
is normalized while routine bodies, defaults, constraint text and comments keep
their text.

Routine grants now include specific methods and future function/procedure/method
scopes, including all methods of a named type. They are fetched in one bulk query
without expansion into the current routines. Future scopes use DB2_ROUTINE_SCOPE
and explicit subject-type fields; logical object names such as FUNCTION *,
PROCEDURE * and METHOD * FOR a qualified type keep shared clone/diff identities
from collapsing distinct scopes. SQL emits the native wildcard form, never these
logical labels as a routine identifier. Historical readers keep their original
query, and wildcard generation is gated to LUW 11.1+.

Real execution also found and corrected these recreation failures:
- Scalar return metadata must prefer ROWTYPE C (the declared result after casting)
  over R, without duplicate header rows.
- Catalog routine text may omit an automatically assigned SPECIFIC name. The
  reader now binds that identity into SQL CREATE DDL, ignoring quoted/commented
  keywords and preserving existing explicit clauses. This preserves grants and
  specific comments when the routine is recreated.
- INDEXTYPE CHAR padding must not reject regular indexes. Catalog PCTFREE=-1
  represents an unspecified setting and is omitted from DDL; invalid values
  below that sentinel still fail.
- DATAPARTITIONS has one storage row even for an ordinary table. Only rows with
  a matching DATAPARTITIONEXPRESSION represent modeled range partitions.
- RCAC predicate trailing whitespace is normalized on read to avoid a growing
  diff after each recreate/read cycle.

Final verification used the repository wrapper and Amazon Corretto 25.0.3:

```powershell
./gradlew.bat :sqlapp-core-db2:test :sqlapp-core-dialect-test:dockerTest --tests 'com.sqlapp.data.db.dialect.test.db2.Db2MetadataReaderTest' --tests 'com.sqlapp.data.db.dialect.test.db2.Db2_1150MetadataReaderTest' -PtestcontainersReuse=true --console=plain
```

All **327 unit tests and 10 real-database tests passed**, zero failures/errors/skips.
Real targets were DB2 Community 11.5.8.0 and 12.1.5.0, five tests each: representative
metadata, sequence configuration, XML/DDL/schema/RCAC/privilege recreation, native
ALTER/module recreation, and specific method GRANT/XML/REVOKE. The recreation
fixture includes global and module weak/strong cursors, nested row/array types,
cursor variables, generated type casts, SQL routine invocation and future grant
scopes. Containers were reused only during this owned verification and both
owned containers were removed afterward. No production/external database was
accessed, no dependency versions were changed, and no generated-file edits were
intended. Initial failing runs above were repaired before this final passing run.
This evidence does not imply exhaustive coverage of historical releases or all
advanced federation/LBAC/physical forms; see the remaining completion gates.

References: IBM [cursor types](https://www.ibm.com/docs/en/db2/11.5.x?topic=statements-create-type-cursor),
[DATATYPEDEP](https://www.ibm.com/docs/en/db2/11.1?topic=views-syscatdatatypedep),
[routine privileges](https://www.ibm.com/docs/en/db2/11.1.0?topic=statements-grant-routine-privileges),
[routine designators](https://www.ibm.com/docs/en/db2/11.5.x?topic=statements-function-method-procedure-designators)
and [ROUTINEPARMS](https://www.ibm.com/docs/en/db2/11.1.0?topic=views-syscatroutineparms).

The batches below retain their historical implementation/verification notes.


Module dependency/routine continuation (LUW 11.1+): supported earlier published
types in the same module can now be used as ordinary/associative array element
types and row field types, as well as variable types. Row -> array -> nested row
-> variable chains reuse the existing Domain/Type/Constant factories. Additive
protected source/field rendering hooks keep standalone type rules unchanged.
Private, forward, recursive and external module type references fail explicitly.
Creation-time ordering checks now include type-source/row-field references and
routine members; missing/equal timestamps prevent inferred replay when multiple
members may depend on one another. No extra SELECT per member is introduced.

SQL routine members can replay a complete native ALTER MODULE definition from
ROUTINE_TEXT when scope, ADD/PUBLISH visibility, kind, local routine name and an
explicit local SPECIFIC name before LANGUAGE SQL match the member inventory.
Quoted identifiers, nested header comments and default string literals are
handled by a header-only scanner. The body remains unchanged, including internal
semicolons and blank lines. Function/Procedure definitions and schema/path
restoration compose the existing native routine replay helper; resulting member
operations retain the owning Package and ALTER operation type. Routine remarks
are now retained in bulk metadata and require complete parent DDL rather than
being silently lost.

This is deliberately limited to matching implemented LANGUAGE SQL routines with
complete native ALTER MODULE source. Generic CREATE text, body-only text,
prototypes, external/PLSQL/wrapped forms without the required header, generated
support functions and member comments still require complete parent definitions.
Routine references inside opaque SQL bodies are not parsed into a dependency
graph; cyclic/prototype-first module construction requires explicit ordered parent
DDL. Actual catalog text forms and recreation remain subject to the live gate.
Cursor type return-row reconstruction remains open: the DATATYPES header alone
is insufficient to infer its full declaration faithfully.

Nine additional tests cover nested type chains, associative index validation,
wrong/private/forward/self references, bulk ordering and query counts, complete
SQL function/procedure replay, overload SPECIFIC identities, Schema CREATE,
XML/clone, quoted names/comments/default literals and mismatched/incomplete
headers. The existing 11.5/12.1.5 fixture now includes a nested type chain and SQL
function/procedure, then invokes the recreated function; it has only been
compiled and has not been executed against a database.

Final verification follow-up: the common repository convention changed to Java
25 during this work while the dialect-test project still requested Java 21.
The plain combined command therefore failed dependency resolution before tests
ran. Verification used a temporary Gradle init script with independent output
under TEMP/sqlapp-db2-java21-verification, setting sourceCompatibility,
targetCompatibility, toolchain.languageVersion and JavaCompile.options.release
to 21 in gradle.projectsEvaluated for Java projects. Repository build settings
were preserved; the temporary script was removed after verification. This does
not resolve the default repository Java-version mismatch. A padded CHAR catalog
LANGUAGE value such as 'SQL     ' is accepted without altering retained metadata.

Java 21: all 313 DB2 unit tests passed (zero failures/errors/skips), and
`:sqlapp-core-dialect-test:compileDockerTestJava` passed. No real database or
Docker tests ran, no dependencies/shared formats changed, and no generated files
were intentionally edited.
References: IBM [array types](https://www.ibm.com/docs/en/db2/11.5.x?topic=statements-create-type-array),
[ALTER MODULE](https://www.ibm.com/docs/en/db2/11.5.x?topic=statements-alter-module)
and [ROUTINES](https://www.ibm.com/docs/en/db2/11.1.0?topic=views-syscatroutines).


Module row-type continuation (LUW 11.1+): module TYPE members with METATYPE F now
retain their fields as a canonical Schema Type model in TYPE_ROW_MODEL. The
additive Db2ModuleMembers.withRowType/getRowType helpers preserve this model
through the existing member snapshot/XML/clone path and return independent
models. Name, kind, row metatype and module schema must agree before recreation;
embedded standalone DDL cannot override the owning module scope.

The reader uses one additional set-based ROWFIELDS query only when module row
types exist: one query for an empty module set, two for ordinary member sets,
and three including all requested row-type fields. Existing TypeColumn reading
retains field ordinal, literal names, built-in type dimensions, string units,
code page, collation and nested type identity. Gaps, duplicate names, missing
fields and row/module scope drift fail explicitly. These WITH UR queries do not
provide a transactionally consistent snapshot during concurrent DDL.

Package CREATE composes Db2CreateTypeFactory through an additive protected
prefix hook to generate ADD/PUBLISH TYPE AS ROW. Supported published row types
can be referenced by later module variables. Unsupported nested/user-defined
field types, constraints, custom collation schemas, member comments and
ambiguous dependency order require complete module DDL. Cursor types, routine
members and generated type-support function association remain open. Custom
field collation schemas are also rejected by standalone row generation instead
of silently losing them; explicit full definitions remain authoritative there.

Five additional module tests and one standalone collation test cover Schema and
direct CREATE, XML/clone, stale model identity/scope, DDL ownership, field order,
missing/duplicate metadata and 20 modules sharing one bulk field query. The
existing 11.5/12.1.5 live fixture now includes a published row type and variable,
and checks fields after drop/recreation; this fixture has only been compiled.

Java 21 validation passed all 304 DB2 tests (zero failures/errors/skips) and
`:sqlapp-core-dialect-test:compileDockerTestJava`. An initial checked-exception
compilation error in the new XML helper was corrected before successful runs.
No external database or Docker tests ran; no generated files were intentionally
edited. Shared model/configuration formats and dialect resolution are unchanged.
References: IBM [ROWFIELDS](https://www.ibm.com/docs/en/db2/11.1.0?topic=views-syscatrowfields)
and [module example](https://www.ibm.com/docs/en/db2/11.5.x?topic=SSEPGG_11.5.0%2Fcom.ibm.db2.luw.apdv.sample.doc%2Fdoc%2Fsqlpl%2Fs-modules-db2.htm).


Module-type continuation (LUW 11.1+): the existing two-query member reader now
retains native type dimensions, nullability, constraints, string units, array
index types, creation path and collation metadata. Package CREATE composes the
existing Domain renderer to emit ADD/PUBLISH TYPE for supported distinct,
ordinary-array and associative-array types. Module variables can refer to an
earlier published supported type in the same module. External, private and
forward references require complete DDL; missing/equal creation timestamps also
prevent inferred ordering for variables with module type references.

Five additional tests cover type/variable XML, clone and Schema CREATE,
distinct constraints, associative array units, bulk metadata/query counts,
dependency ordering and explicit rejection of unsupported components. The type
prefix and variable type-rendering hooks are protected additive APIs; global
variable rules are unchanged. No shared model or dependency changes were needed.

Generated supporting functions are not silently discarded. Catalog snapshots
containing these functions still require complete module DDL until their exact
association/replay is supported. Row/cursor types, routine members, member
comments, custom collation schemas and PL/SQL packages also remain full-DDL
cases. This batch does not close all module reconstruction gaps.

Java 21 verification: all 298 DB2 tests passed with zero failures/errors/skips;
`:sqlapp-core-dialect-test:compileDockerTestJava` passed. Real database and Docker
tests were not executed. No generated files were intentionally changed.
References: IBM [DATATYPES](https://www.ibm.com/docs/en/ias?topic=views-syscatdatatypes)
and [ALTER MODULE](https://www.ibm.com/docs/en/db2/11.5.x?topic=statements-alter-module).


Module-member batch (LUW 11.1+): module headers and all member inventories are
read in two set-based queries for the requested module set (one header query
when no modules exist). MODULEOBJECTS joins condition, variable, routine and type
catalogs, retaining kind, published/user-defined state, literal names, routine
SPECIFIC identity, source/type/default/context attributes and creation times.
Counts must agree between header and member snapshots. Detected count/scope drift, invalid flags and duplicate identities fail
explicitly; these two WITH UR queries do not establish transactionally consistent
metadata under every concurrent DDL change. Aliases remain
Synonym objects and are not duplicated as modules; old dialects are unchanged.

`Db2ModuleMembers.get(module)` exposes an immutable, versioned snapshot stored in
the existing Package specifics. The XML/clone path retains it without changing
shared Schema formats. Package CREATE automatically replays supported user-defined
CONDITION and built-in VARIABLE members with ADD/PUBLISH visibility. Conditions
retain optional SQLSTATE; variables retain type dimensions, string units,
DEFAULT/CONSTANT expression and creation-time schema/path. A small protected
prefix hook composes the existing global-variable renderer/validators; module
variables do not duplicate those rules. New member operations refer to the
owning Package and have ALTER operation type.

Module member source ordering uses catalog creation times. When multiple members
include variable defaults, missing/equal timestamps mark ordering unknown and
prevent inferred replay; a caller can provide an explicitly ordered snapshot
through `Db2ModuleMembers.set(module, members)`. The setter derives MEMBER_COUNT
from the supplied list, defaults an otherwise untyped Package to a SQL module,
and retains other specifics. Existing PL/SQL markers are not inferred or overwritten.
Unknown member attributes,
unsupported scopes/types, custom collation schemas, system-generated members,
member comments, routines, types and PL/SQL packages require complete parent
CREATE/ALTER MODULE definitions. Their inventory/source information is retained;
this is not automatic routine/type/PLSQL member reconstruction. Full definitions
remain authoritative and do not require duplicate member metadata. No incomplete
empty module is returned as a recreation plan for unsupported members.

Seven new tests cover XML/clone/Schema CREATE, visibility, generic conditions,
variable units and defaults, all member kinds and overloaded routine identities,
immutable snapshots, malformed formats/unknown JSON, scope mismatch, incomplete
counts, invalid flags and ambiguous order. The existing bulk test now checks
20 modules with 60 members using exactly two SELECTs. Global variable and module
recreation tests remain included. Early compilation failures were fixed in the
new metadata error handling and test lambda, with no shared API changes.

The existing disposable 11.5/12.1.5 fixture now creates a condition/variable module,
reads it through Schema XML, recreates it and rereads the member count. This is
source/compile coverage only until an explicitly authorized real test run.
Existing APIs remain compatible; the typed snapshot API and protected variable
prefix hook are additive. No new dependency or generated-file edits are intended.

Final Java 21 validation passed `:sqlapp-core-db2:test` with all 293 tests
(zero failures/errors/skips), plus
`:sqlapp-core-dialect-test:compileDockerTestJava` including module recreation
assertions. `git diff --check` passed for affected files. No external database
or Docker tests were executed and no generated files were intentionally edited.

References: IBM [MODULEOBJECTS](https://www.ibm.com/docs/zh/db2w-as-a-service?topic=views-syscatmoduleobjects),
[CONDITIONS](https://www.ibm.com/docs/es/db2/11.5.x?topic=views-syscatconditions),
[VARIABLES](https://www.ibm.com/docs/ja/db2/11.5.x?topic=views-syscatvariables),
[ROUTINES](https://www.ibm.com/docs/en/db2/11.1.0?topic=views-syscatroutines),
and [ALTER MODULE](https://www.ibm.com/docs/en/db2/11.5.x?topic=statements-alter-module).

Logical XML-index batch (LUW 11.1+): the modern index query starts from
SYSCAT.INDEXES, left-joins key columns, and joins SYSCAT.INDEXXMLPATTERNS in the
same bulk query. Logical XVIL indexes retain XML_PATTERN, XML_TYPEMODEL,
XML_DATATYPE, XML_HASHED, XML_LENGTH and XML_SCALE in specifics. Indexes without
key rows are retained as headers instead of silently disappearing. Their missing
components still require an explicit complete CREATE definition for recreation.
Internal XPTH/XRGN/XVIP support indexes are excluded, matching IBM's distinction
between user-created logical indexes and database-managed physical indexes.
Older query resources/read behavior remain unchanged; no N+1 query is added.

The shared Index plus one XML-column reference now recreates supported logical
XML indexes with GENERATE KEY USING XMLPATTERN ... AS SQL ... . Supported SQL
conversion types are DOUBLE, INTEGER, DATE, TIMESTAMP, DECIMAL(precision,scale),
VARCHAR(length), and VARCHAR HASHED. TYPEMODEL Q/R recreates IGNORE/REJECT INVALID
VALUES respectively. Pattern text, including namespaces, quotes and newlines,
is preserved as a SQL character literal. Existing name quoting, uniqueness,
comments and supported ordinary physical options remain composed with the XML
clause. No shared Schema/API format or module dependency is added. The metadata
fields are optional advanced controls for manually modeled XML indexes; normal
reader-to-CREATE use requires no new configuration.

INCLUDE, descending/random/expression keys, CLUSTER, non-XML source columns and
EXCLUDE NULL KEYS are rejected for modeled XML indexes. Missing/unsupported type
metadata requires a full native definition. Repeated identical pattern rows
are coalesced without duplicating columns; conflicting pattern/type/key-order
rows fail explicitly instead of dropping data. Multiple different patterns,
other specialized index families and arbitrary XML pattern semantic validation
remain outside this implementation. VARCHAR lengths must be positive and fit
the catalog length field; actual key/page-size limits remain database validation.
A supplied full native definition remains authoritative and bypasses component
requirements. XML compression ALTER remains excluded from the regular-index
ALTER path. DialectResolver and historical registry mappings are unchanged.

Five focused tests cover 20 logical plus physical indexes in one query,
XML/clone/native SQL, type and invalid-value modes, hashed values, missing and
invalid components, conflicting rows, full-DDL fallback and historical isolation.
The initial focused compilation caught an invalid compound var declaration in
the new test fixture, which was corrected. The existing 11.5/12.1.5 disposable
ALTER fixture now also inserts XML data, reads/recreates an XML index through
Schema XML, excludes internal index rows and rereads the result. These real-DB
assertions are compiled only; no Docker or external database execution occurred.

Final Java 21 validation passed `:sqlapp-core-db2:test` with all 286 tests
(zero failures/errors/skips), followed by
`:sqlapp-core-dialect-test:compileDockerTestJava` with the XML recreation fixture.
An earlier combined invocation was not executed because automatic approval
review could not complete under the usage limit; retrying the same approval
path succeeded. No external database/Docker tests or intentional generated-file
edits occurred. `git diff --check` passed for affected files.

References: IBM [SYSCAT.INDEXXMLPATTERNS](https://www.ibm.com/docs/en/db2/11.1?topic=views-syscatindexxmlpatterns),
[SYSCAT.INDEXES](https://www.ibm.com/docs/en/db2/11.1?topic=views-syscatindexes),
[logical and physical XML indexes](https://www.ibm.com/docs/en/db2/11.5.x?topic=indexing-logical-physical-indexes-over-xml-data),
and [CREATE INDEX](https://www.ibm.com/docs/en/db2/11.1.0?topic=statements-create-index).

Native ALTER batch (LUW 11.1+): modeled sequences support INCREMENT BY,
MINVALUE/NO MINVALUE, MAXVALUE/NO MAXVALUE, CYCLE/NO CYCLE, CACHE/NO CACHE and
ORDER/NO ORDER changes. The generator emits only changed clauses and never
infers RESTART from START, lastValue or a cache allocation boundary. New CACHE
settings require an explicit size of at least 2. Type/name/START/runtime-state
changes, unsupported specifics and changes to authoritative full definitions
still require explicit plans. NEXTCACHEFIRSTVALUE-only drift is recognized as
allocation metadata and produces no DDL; unrelated specifics are not ignored.
CREATE's existing vendor validation is reused for changed sequence settings.

Regular index compression changes use ALTER INDEX ... COMPRESS YES/NO through
direct and Table/Schema paths rather than DROP/CREATE. The canonical compression
property takes precedence over supplemental raw COMPRESSION metadata. Temporary,
specialized and full-definition index compression alterations fail explicitly.
Physical index reorganization is neither generated nor executed; compression
changes take effect physically only after the separately planned rebuild/REORG.
Structural table-index changes retain the existing recreation path. Direct
structural index ALTER requires an explicit recreation plan.

Comments on sequences, indexes, views, triggers and aliases can be updated,
cleared with IS NULL, or set to an empty string without object replacement.
Shared comment generation retains literal identifier quoting and character
escaping. View/trigger/alias structural changes still require replacement plans.
Unchanged diffs produce no SQL. ALTER factories dispatch added/deleted objects
to CREATE/DROP and reject target-only calls that lack an original model, instead
of accidentally returning CREATE SQL. Existing method signatures/XML are retained;
these target-only calls now fail with an actionable message. Older version
registries and resolver mappings are unchanged. No catalog query was added.

New tests exercise direct, Table, Schema and Catalog diffs, XML round trips,
sequence settings and allocation drift, compression toggling, comment clearing,
unsupported forms, and added/deleted/unchanged lifecycle dispatch. The first
compilation attempts exposed generic type issues in the test helper; these were
corrected without production API changes. Real ALTER assertions were added to
the existing disposable-container 11.5 and 12.1.5 test classes; they are compiled
only in this work, never executed against a database or Docker daemon.

The concrete remaining work and completion criteria are tracked in
[Db2 completion gates](db2-dialect-completion.md). The implementation is still
not a claim of complete PostgreSQL parity or live compatibility.

Final Java 21 validation passed `:sqlapp-core-db2:test` with all 281 tests
(zero failures/errors/skips) and
`:sqlapp-core-dialect-test:compileDockerTestJava`, including the new real-ALTER
fixture. The 11.5/12.1.5 fixtures were compiled, not executed.
`git diff --check` passed for affected files. No generated files were
intentionally edited.

References: IBM [ALTER SEQUENCE](https://www.ibm.com/docs/en/db2/11.1.0?topic=statements-alter-sequence),
[ALTER INDEX](https://www.ibm.com/docs/en/db2/11.1?topic=statements-alter-index),
[index compression](https://www.ibm.com/docs/en/db2/11.1?topic=compression-index),
and [COMMENT](https://www.ibm.com/docs/en/db2/11.1?topic=statements-comment).

Index recreation follow-up (LUW 11.1+): DROP INDEX now resolves the catalog
INDEX_SCHEMA rather than assuming the parent table's schema, including when a
Table diff removes an index. Table-diff CREATE/DROP now delegate to the same
registered index factories, retaining expression context and comments on
recreation rather than using the generic inline renderer. Native schema/index names are individually quoted.
Modeled CREATE escapes embedded quotes in index, table/schema, key and INCLUDE
column identifiers while retaining existing ordinary-name rendering. A distinct
index/table schema keeps the table target qualified even when ordinary schema
decoration is disabled. Full native CREATE definitions can be replayed without
a parent table; modeled indexes without a table still fail with a clear error.

Expression text collections are lines, not distinct expressions. Multiline keys
with blank lines are joined as one parenthesized expression; empty/null/NUL text
is rejected through the existing DB2 text helper. FUNC_PATH is restored for full
native definitions as well as modeled expression keys. Native DDL remains
authoritative for specialized indexes. Legacy expression-version restrictions
are retained. No reader query or N+1 access was introduced, and DialectResolver
mappings are unchanged. The dedicated DROP factory is registered only at 11.1+.
The 12.1.5 VECTOR-specific modeled CREATE renderer is otherwise unchanged.

Public API signatures, shared Schema XML and dependencies are unchanged. Changes
are in sqlapp-core-db2 and this document. Tests cover XML/native schema identity,
embedded quote identifiers, multiline expressions, full-definition creation
without a table, function-path restoration, and index removal through Table diff.
Five new index recreation tests passed on Java 21, together with the existing
expression/VECTOR tests. The initial table-diff removal test exposed the generic
inline DROP bypass; the dedicated delegation fixes both DROP and CREATE paths.
The old expression validation fixture now uses NUL as invalid text; multiple
lines are a supported expression representation. Arbitrary specialized index
reconstruction, physical ALTER execution and dependency planning remain separate.
No external database or Docker execution is authorized by this work.

Final Java 21 validation passed `:sqlapp-core-db2:test` (272 tests,
zero failures/errors/skips) and
`:sqlapp-core-dialect-test:compileDockerTestJava` (compilation only).
`git diff --check` passed for the affected files. No external database/Docker
execution or intentional generated-file edits occurred.

References: IBM [DROP](https://www.ibm.com/docs/en/db2/11.1.0?topic=statements-drop)
and [CREATE INDEX](https://www.ibm.com/docs/en/db2/11.5.x?topic=statements-create-index).

Alias recreation follow-up (LUW 11.1+): dedicated factories quote schema, alias,
and target identifiers individually for TABLE, SEQUENCE and MODULE aliases,
including literal dots and embedded quotes. Private/public aliases retain their
kind through XML/clone and emit target-specific COMMENT ON [PUBLIC] ALIAS ...
FOR TABLE/MODULE/SEQUENCE statements. DROP uses the same identity and kind.
Complete multiline CREATE definitions and explicitly delimited scripts use the
existing DB2 definition replay helper; native definitions do not require duplicate
target fields. Missing targets, unsupported remote database links and unknown
modeled alias kinds fail explicitly. Modified aliases require an explicit
replacement plan for dependencies rather than silently issuing another CREATE.
Alias-chain dependency order is still caller supplied; it is not inferred here.

The alias reader now selects the 9.7+ catalog union when the selected Dialect
supports it, even with empty ProductVersionInfo. The legacy path handles null
major/minor version values safely, retains the older table-only query, and still
uses explicit supplied version information when available. This adds no catalog
columns or per-alias SELECTs. Module aliases remain Synonym objects; the modern
module reader continues excluding them, avoiding duplicate module recreation.
DialectResolver mappings and older alias SQL factories are unchanged.

Focused Java 21 validation passed all 13 related tests (four new recreation tests
plus existing public-alias and object-recreation tests). The initial run exposed
the legacy null-version exception; the reader now handles it explicitly. Tests
cover reader/XML/native SQL/comments, three kinds and both visibility modes,
complete-definition scripts, invalid inputs, direct/Schema replacement guards,
and 30 aliases fetched in one query. Public API signatures, shared Schema XML
and dependencies are unchanged. Implementation changes belong to sqlapp-core-db2;
no generated-file edits or external database/Docker executions are intentional.

Final validation on Java 21 passed `:sqlapp-core-db2:test` (267 tests,
zero failures/errors/skips) and
`:sqlapp-core-dialect-test:compileDockerTestJava` (compilation only).
`git diff --check` passed for affected files.

References: IBM [CREATE ALIAS](https://www.ibm.com/docs/ja/db2/11.5.x?topic=statements-create-alias)
and [COMMENT](https://www.ibm.com/docs/en/db2/11.1?topic=statements-comment).

Sequence recreation follow-up (LUW 11.1+): the versioned sequence query resolves
DATATYPEID against SYSCAT.DATATYPES in one bulk join, restricted to non-module
types. This preserves DECIMAL(5/10/19,0) instead of mistaking precision for the
SMALLINT/INTEGER/BIGINT type, and retains schema-qualified distinct type identity.
Unresolved types fail explicitly. Earlier dialects retain the original query
and precision-based representation; DialectResolver mappings are unchanged.
NEXTCACHEFIRSTVALUE is retained in specifics as an allocation boundary; it is
not exposed as the model's last assigned value. Recreating a sequence uses its
configured START, never an inferred restart based on cached allocation state.

The modern factory emits CREATE SEQUENCE without an implicit OR REPLACE,
quotes schema and sequence names individually, and emits COMMENT ON SEQUENCE.
DROP uses quoted identifiers and explicit RESTRICT. Complete multiline definitions
remain authoritative and can use the existing explicit-terminator script path.
Modeled generation preserves integral numeric types, min/max/start/increment,
cycle/cache/order settings and native distinct types. Built-in type-name-only
models support SMALLINT, INT/INTEGER, BIGINT, DECIMAL/NUMERIC. Conflicting model
and named types, nonzero scale, invalid decimal precision, zero increments and
reversed bounds fail explicitly. Validation reads scale before cloning because
the existing shared Sequence XML/clone representation does not retain scale;
Db2 sequences require scale zero. Shared Schema APIs and XML formats are unchanged.

Sequence modifications through direct or Schema diffs require an explicit ALTER
plan preserving live allocation state; they never implicitly restart or replace
the object. Generic dependency planning and automatic live-state transfer are
not implemented. Distinct types must exist before sequence execution; automatic
reordering for arbitrary type/sequence dependencies is not inferred here.
Manual distinct-type models use DataType.OTHER and SEQUENCE_TYPE_SCHEMA/NAME
specifics. No per-sequence SELECT or external DB execution is introduced.

The focused Java 21 run passed all 11 sequence tests, including six new recreation
tests for reader/XML/native DDL, quoting/comments, exact large values, type-name
models, type conflicts, one query for 20 sequences, historical isolation and
Schema diff guards. The initial invalid-scale test serialized the model before
validation; it now checks the original input directly, and validation was also
moved before cloning. Changes belong to `sqlapp-core-db2` and this document;
no dependency version or generated-file edits are intentional.

Final Java 21 validation passed `:sqlapp-core-db2:test` with all 263 tests
(zero failures/errors/skips) and
`:sqlapp-core-dialect-test:compileDockerTestJava` (compilation only).
`git diff --check` passed for affected files. External databases and Docker
were not executed.

References: IBM [SYSCAT.SEQUENCES](https://www.ibm.com/docs/es/db2/11.1.0?topic=views-syscatsequences),
[SYSCAT.DATATYPES](https://www.ibm.com/docs/en/db2/11.1?topic=views-syscatdatatypes),
[CREATE SEQUENCE](https://www.ibm.com/docs/ja/db2/11.1.0?topic=statements-create-sequence),
and [DROP](https://www.ibm.com/docs/en/db2/11.1.0?topic=statements-drop).

Trigger recreation follow-up (LUW 11.1+): the versioned bulk catalog query now
includes valid, invalid and inoperative triggers, retaining the raw VALID state
as well as the model validity flag. EVENTINSERT/EVENTUPDATE/EVENTDELETE preserve
multiple-event triggers instead of a blank event label. Creation-time QUALIFIER
and FUNC_PATH are restored before authoritative full CREATE TRIGGER replay.
Multiline bodies and internal semicolons use the shared DB2 definition replay
path. Trigger remarks are recreated with COMMENT ON TRIGGER, and DROP/comment
names quote schema and trigger identifiers separately, including literal dots
and embedded quotes. No per-trigger query is added. Older readers and factory
registries retain their prior behavior; DialectResolver mappings are unchanged.

Native TEXT remains the complete definition; REFERENCING/WHEN/transition table
and compound SQL syntax are not inferred from partial modeled bodies. A missing
complete definition fails with an actionable error. Modified triggers require
an explicit replacement plan because replacing them can change activation order.
The modern reader retrieves triggers in creation-time order; collection/Schema
CREATE sorts by creation timestamp when every timestamp is present, retaining
input order for ties or when timestamps are missing. Manual snapshots without
timestamps must supply their desired activation order. Cross-schema activation
order and arbitrary dependencies are not globally inferred by Catalog CREATE.
Restoring invalid objects recreates their DDL; it does not force a successfully
recreated trigger back into its original invalid state. Default string-unit
settings and definer/authorization environments are not restored here.

Public API signatures, Schema XML format and dependencies are unchanged. Changes
are confined to `sqlapp-core-db2` and this document. Focused tests cover reader,
XML/clone, CREATE/DROP/comments, invalid and multiple-event objects, historical
query selection, one query for 20 triggers, explicit replacement errors, and
creation-order replay. An initial focused failure was a mock result-set column
case mismatch for remarks; the corrected five focused tests pass on Java 21.
No external database or Docker execution was performed.

Final validation: Java 21, `:sqlapp-core-db2:test` passed all 257 tests with
zero failures/errors/skips. The dependent
`:sqlapp-core-dialect-test:compileDockerTestJava` check was UP-TO-DATE.
`git diff --check` passed for the affected files. No generated files were
intentionally edited.

References: IBM [SYSCAT.TRIGGERS](https://www.ibm.com/docs/ja/db2/11.1.0?topic=views-syscattriggers),
[CREATE TRIGGER](https://www.ibm.com/docs/ja/db2/11.1?topic=statements-create-trigger),
and [trigger activation order](https://www.ibm.com/docs/en/db2/11.1.0?topic=objects-triggers).

Routine replay and multiline-definition follow-up (LUW 11.1+): function and
procedure readers retain QUALIFIER/FUNC_PATH and procedure execution attributes
from the existing bulk routine query. CREATE restores schema/path before replay;
COMMENT uses SPECIFIC identity. Native names, SPECIFIC names, argument names and
table-return field names escape embedded quotes. SQL procedure body generation
preserves DYNAMIC RESULT SETS, SQL data access, determinism and COMMIT ON RETURN.
Invalid catalog values fail explicitly. For requested bodies whose offset is
unavailable/out of range, PL/SQL dialects, or autonomous routines, the reader
retains complete catalog CREATE text instead. Disabling both statement and
definition reading still suppresses both. Earlier dialects retain the original
routine metadata/generation path; DialectResolver mappings are unchanged.

Schema `definition` and `statement` collections contain **lines**, not statements.
The DB2 factories now join these lines before validating/replaying native DDL,
preserving blank lines and internal semicolons. This corrects earlier per-line
replay for tables, views, MQTs, indexes, types, domains, variables, modules and
nicknames. A variable DEFAULT/CONSTANT expression may also span multiple lines.
A multi-operation definition must start with an explicit Db2 CLP terminator
directive, for example:

```sql
--#SET TERMINATOR @
CREATE MODULE APP.M@
ALTER MODULE APP.M PUBLISH PROCEDURE P() LANGUAGE SQL
BEGIN
  VALUES 'semicolon;inside';
END@
```

The existing Db2 splitter handles such scripts. Without this explicit directive,
the entire definition remains one operation, so a SQL routine body is never split
on its internal semicolons. Line boundaries alone never designate operations.
This clarifies earlier references below to "ordered definitions": they mean
explicitly delimited scripts, not one SQL operation per collection element.
The Schema XML format and public APIs are unchanged; scripts previously supplied
as independent unterminated list elements need explicit terminators. No query per
routine/argument was added. External routines and unsupported SQL forms still
require complete executable definitions; this is not general dependency planning.

Validation for this follow-up: Java 21, `:sqlapp-core-db2:test` passed all
252 tests (zero failures/errors/skips). The dependent
`:sqlapp-core-dialect-test:compileDockerTestJava` task also completed successfully
(compilation only). Focused testing first exposed two invalid
test fixtures (NUL text cannot be XML serialized; multiline text must be set as
lines), which were corrected. One compilation run was interrupted after excessive
inference of heterogeneous recursive Schema types; explicitly targeting the
common named-object type allowed the test compilation to finish. No external
Db2 connection, Docker execution or intentional generated-file edits occurred.

References: IBM [SYSCAT.ROUTINES](https://www.ibm.com/docs/en/db2/11.1.0?topic=views-syscatroutines),
[SQL procedures](https://www.ibm.com/docs/en/db2/12.1.x?topic=statements-create-procedure-sql),
and [COMMENT](https://www.ibm.com/docs/en/db2/11.1?topic=statements-comment).

View creation-context follow-up (LUW 11.1+): the versioned view reader preserves
the creation-time default schema and function path, remarks, timestamps, validity,
read-only state and VIEWCHECK alongside authoritative full CREATE text. The
DB2_VIEW_TYPE marker distinguishes ordinary and typed views; typed views require
complete definitions on recreation. Modern view CREATE/DROP and comment targets
quote identifiers individually, including embedded quotes and literal dots.
The ordinary view factory restores that context before replay, preventing unqualified
source tables/functions from being resolved against a different schema/path.
Manually modeled query views can supply ordered column names and LOCAL/CASCADED
CHECK OPTION through VIEWCHECK L/C (N means none); column data types are not
duplicated in the view column list. View and column comments are emitted
separately. Full definitions own their embedded CHECK OPTION and column clauses.
View/MQT definition collections hold lines of complete native DDL. Multiline
DDL is replayed as one operation. Scripts beginning with an explicit
`--#SET TERMINATOR @` directive are split into ordered SQL operations. MQT definitions and
view bodies are validated for empty/NUL text. Modified views require an explicit
replacement plan for dependent objects and privileges rather than an implicit
replacement. Earlier view SQL/registry paths remain unchanged; metadata queries
are set-based with no added per-view SELECTs.
Tests cover reader/XML/CREATE context replay, literal identifiers, comments,
modeled checks, ordered view/MQT definitions, invalid inputs, replacement guards
and 20 views in one query. This does not add arbitrary dependency ordering,
typed-view reconstruction, default string-unit environment restoration, MQT
refresh execution or modeled query-only MQT creation.
References: IBM [view catalog](https://public.dhe.ibm.com/ps/products/db2/info/vr6/htm/db2d0/db2d0341.htm)
and [CREATE VIEW](https://www.ibm.com/docs/en/db2/11.1.0?topic=statements-create-view).
Validation: Java 21, the five focused Db2ViewRecreationTest tests passed, followed
by all 240 tests in `:sqlapp-core-db2:test` with zero failures. The combined
invocation's dependent `:sqlapp-core-dialect-test:compileDockerTestJava` task
initially failed to read shared-core class files; rerunning that task separately
then compiled successfully. Earlier focused failures exposed embedded-quote
handling and a mock remarks-column label; both were corrected. No real database
or Docker tests ran. Existing API/configuration contracts were retained and no
generated files were manually edited.

Row-table physical options follow-up (LUW 11.1+): table metadata retains the
resolved organization/type, clustering kind, append mode, lock granularity and
volatile cardinality without additional catalog queries. Canonical compression
types distinguish VALUE, ROW STATIC, ROW ADAPTIVE and their VALUE combinations.
For a manually modeled table, `setCompression(true)` alone selects ADAPTIVE,
matching Db2's explicit COMPRESS YES default; optional compression type strings
are case-insensitive. A catalog row with an unresolved mode is not guessed.
CREATE emits explicit row organization and compression mode; the prior 10.1
compression hook is bypassed on modern dialects to prevent duplicate clauses.
PCTFREE (0..99), APPEND ON/OFF, LOCKSIZE ROW/TABLE and VOLATILE CARDINALITY are
emitted as separate ALTER statements immediately after CREATE and before indexes
and comments. Catalog PCTFREE -1 remains unspecified. These are creation replay
operations, not an automatic physical-options migration planner.
Complete table definitions own their options and receive no inferred duplicate
ALTERs. Column organization, typed tables, MDC/insert-time clustering and block
insert locking need complete DDL; they cannot silently become ordinary row
tables. Unknown compression modes and malformed physical flags fail clearly
when generating SQL. Older dialects and nickname generation retain their
previous paths. Tablespace, index-tablespace and LOB-tablespace names remain
separate canonical model properties.
Tests cover reader/XML/SQL recreation, all compression combinations, option
ordering, validation, full DDL precedence and 20 table headers with one query.
References: IBM [SYSCAT.TABLES](https://www.ibm.com/docs/en/db2/11.5.x?topic=views-syscattables),
[compression](https://www.ibm.com/docs/en/db2/11.1.0?topic=compression-creating-table-that-uses)
and [ALTER TABLE](https://www.ibm.com/docs/en/db2/12.1.x?topic=statements-alter-table).
Validation: Java 21, `./gradlew.bat :sqlapp-core-db2:test
:sqlapp-core-dialect-test:compileDockerTestJava --console=plain` succeeded on the
final run: 235 DB2 tests, zero failures; dependent Docker compilation was
up-to-date after a successful retry. An earlier dependent compilation failed
because MySQL/SQL Server classes were unavailable; it was not fixed by changing
those modules. The first focused run also required a correction to the mock
ResultSet's statistics metadata. All five physical-options tests now pass.
No external database or Docker tests ran, public APIs changed, or generated
files were manually edited.

IDENTITY recreation follow-up (LUW 11.1+): column CREATE SQL now honors ALWAYS
versus BY DEFAULT, START WITH, INCREMENT BY, MINVALUE/MAXVALUE, CYCLE/NO CYCLE,
CACHE/NO CACHE and ORDER/NO ORDER. Missing generation mode in manually modeled
columns retains the prior ALWAYS default. Invalid bounds, zero increments,
cache size 1/negative sizes, DEFAULT conflicts, fractional decimal identity
types and bounds outside the column's numeric range fail explicitly. The normal
path supports SMALLINT/INTEGER/BIGINT and DECIMAL/NUMERIC precision 1..31 with
scale zero; distinct numeric identity types need complete table DDL.
Reader values outside Long range are retained exactly in DB2_IDENTITY_START,
DB2_IDENTITY_INCREMENT, DB2_IDENTITY_MINVALUE or DB2_IDENTITY_MAXVALUE specifics.
The corresponding common Long-valued identity property is left unspecified,
avoiding wrapped values in Schema XML. SQL uses a modeled Sequence value when
present, otherwise the exact Db2 specific, so ordinary explicit overrides still
take precedence. This exact-value XML preservation covers reader-produced
snapshots; callers authoring large values should use the exact specifics or
complete DDL rather than common Long-valued XML attributes. Existing older
reader/SQL behavior remains unchanged. No catalog queries or public APIs were
added. Current allocation state is not used as START WITH, and identity RESTART
or automatic ALTER planning is not implemented by this change.
Tests cover reader/XML/CREATE replay, descending sequences, all option flags,
31-digit bounds, invalid combinations and 20 identities with one bulk query.
References: IBM [COLIDENTATTRIBUTES](https://www.ibm.com/docs/en/db2/11.1.0?topic=views-syscatcolidentattributes)
and [CREATE TABLE](https://www.ibm.com/docs/en/db2/11.5.x?topic=statements-create-table).
Validation: Java 21, `./gradlew.bat :sqlapp-core-db2:test
:sqlapp-core-dialect-test:compileDockerTestJava --console=plain` succeeded:
230 DB2 tests, zero failures; dependent Docker test sources compiled.
All five focused identity tests passed. No external database or Docker tests
ran, public APIs changed, or generated files were manually edited.

LOB/XML storage follow-up (LUW 11.1+): modern column readers retain COMPACT,
INLINE_LENGTH and COLLATIONSCHEMA alongside existing LOGGED and collation-name
metadata. DB2_LOB_OCTET_LENGTH preserves the catalog byte length independently
of declared Unicode string units through Schema XML. Column type SQL emits
LOGGED/NOT LOGGED, COMPACT/NOT COMPACT and nonzero INLINE LENGTH before nullability
and generation clauses. Modern XML columns retain the native SQLXML model type
and render as XML rather than a length-selected XMLVARCHAR compatibility type.
Native LOB inline lengths are checked against their
byte-size descriptor minimum; XML requires at least 292 bytes; both are bounded
by 32673. Zero means no explicit inline clause. Invalid flags, malformed lengths
and incompatible types fail clearly. A complete table definition remains the
escape hatch for structured types and distinct-LOB storage whose base type
cannot be resolved safely. Old readers retain their previous LOGGED behavior;
explicit modeled replay is limited to 11.1+. No catalog queries were added.
Collation schema is supplemental read metadata here; this change does not emit
a per-column COLLATE clause or recreate database collation settings.
Tests cover reader/XML/CREATE recreation, Unicode byte versus unit lengths,
LOB/XML boundaries and one query for 20 tables.
References: IBM [CREATE TABLE](https://www.ibm.com/docs/en/db2/11.5.x?topic=statements-create-table)
and [SYSCAT.COLUMNS](https://www.ibm.com/docs/en/db2/12.1.x?topic=views-syscatcolumns).
Validation: Java 21, `./gradlew.bat :sqlapp-core-db2:test
:sqlapp-core-dialect-test:compileDockerTestJava --console=plain` succeeded:
225 DB2 tests, zero failures; dependent Docker test sources compiled.
The initial focused XML test exposed native XML type loss and compatibility
type rendering; both were fixed and all five focused tests then passed.
No external database or Docker tests ran, public APIs changed, or generated
files were manually edited. Storage-option ALTER planning is not added here.

Generated-column/default follow-up (LUW 11.1+): the versioned columns1110 query
uses the current catalog DEFAULT instead of preferring IMPLICITVALUE (the value
recorded when an existing column was added). Earlier readers retain columns.sql.
Generated expression TEXT is mapped from its catalog `AS (...)` wrapper into the
canonical Column.formula and recreates as GENERATED ALWAYS AS (...). Native SQL
also replays IMPLICITLY HIDDEN and GENERATED ALWAYS/BY DEFAULT FOR EACH ROW ON
UPDATE AS ROW CHANGE TIMESTAMP. Row-change columns require TIMESTAMP(6) NOT NULL.
Generated expressions cannot silently coexist with DEFAULT, IDENTITY, temporal
generation or a conflicting generation mode. Missing expressions, system-managed
hidden columns and unknown hidden attributes require complete table DDL rather
than falling back to an ordinary column. The existing temporal model still owns
row-begin/end and transaction-start generation. No per-object queries were added.
Tests cover reader/XML/CREATE recreation, old versus modern default queries,
generation modes, invalid combinations, authoritative complete definitions and
20 generated columns across 20 tables with a single query.
References: IBM [SYSCAT.COLUMNS](https://www.ibm.com/docs/en/db2/11.5.x?topic=views-syscatcolumns)
and [CREATE TABLE](https://www.ibm.com/docs/en/db2/11.5.x?topic=statements-create-table).
Validation: Java 21, `./gradlew.bat :sqlapp-core-db2:test
:sqlapp-core-dialect-test:compileDockerTestJava --console=plain` succeeded:
219 DB2 tests, zero failures, and dependent Docker test sources compiled.
No external database or Docker tests ran, public APIs changed, or generated
files were manually edited. This implements CREATE recreation; arbitrary ALTER
of generated-column expressions remains outside the supported modeled path.

Table-column type follow-up: LUW 11.1+ readers preserve resolved user-defined
type identity as a qualified, individually quoted OTHER type instead of
reclassifying a same-named built-in type. The 10.5+ string-unit reader no longer
overwrites this identity. Native LOB types are retained even at small lengths;
their declared lengths survive Schema XML through the DB2_LOB_LENGTH specific
because the shared XML model omits ordinary length attributes for LOBs. The
specific is updated to the declared unit length for Unicode LOBs.
Db2 column SQL now emits canonical string units (10.5+), FOR BIT DATA for modern
catalog character columns with code page zero, and explicit known LOB lengths.
Incompatible units, missing lengths and unsupported version combinations fail
clearly. Existing VECTOR handling and full table definitions remain available.
No SQL catalog columns or per-column queries were added. Tests exercise reader
to XML to CREATE TABLE recreation, quoted user types, Unicode VARCHAR/VARGRAPHIC,
binary character columns, BLOB/CLOB lengths and one query for 20 tables.
Reference: IBM [SYSCAT.COLUMNS, LUW 11.1](https://www.ibm.com/docs/en/db2/11.1.0?topic=views-syscatcolumns).
The older reader representation is retained; automatic structured/reference
table reconstruction and arbitrary dependency ordering remain limitations.
Validation: Java 21, `./gradlew.bat :sqlapp-core-db2:test
:sqlapp-core-dialect-test:compileDockerTestJava --console=plain` executed
214 DB2 unit tests, zero failures. The combined invocation failed later during
dependent Docker test compilation with unrelated Firebird class-file errors;
the DB2 test task itself succeeded. A separate rerun of
`./gradlew.bat :sqlapp-core-dialect-test:compileDockerTestJava --console=plain`
then compiled successfully without source changes for the Firebird error.
Initial focused failures exposed LOB length omission in XML and small CLOB
reclassification; both were fixed before the successful focused/full runs.
No external database or Docker tests ran, no public API changed, and no
generated files were manually edited.

Function return-type follow-up (LUW 11.1 and later): scalar return metadata now
retains type schema/module, code page, declared string units and locator status
alongside length and scale. Table/row return columns are read in one additional
set-based ROUTINEPARMS query, ordered by schema, SPECIFIC identity and ordinal.
The ordinary modern reader no longer parses CREATE text to discover return
columns; legacy readers and explicit parser calls retain their previous path.
SQL generation shares the argument renderer for qualified user types and native
string units, with complete function definitions still authoritative. Locator
or otherwise unsupported return types require complete DDL. Missing catalog
return columns cannot be reconstructed from a body alone. PL/SQL compatibility
and specialized return types remain outside this modeled path.
Tests cover scalar metadata, native units and qualified types after XML, legacy
parser compatibility, and 20 overloads across two schemas with 40 return columns
using two queries total (function headers plus all return columns).
Reference: IBM [SYSCAT.ROUTINEPARMS](https://www.ibm.com/docs/en/db2/12.1.0?topic=views-syscatroutineparms).
Validation: Java 21, `./gradlew.bat :sqlapp-core-db2:test
:sqlapp-core-dialect-test:compileDockerTestJava --console=plain` succeeded:
210 DB2 tests, zero failures; Docker test source compilation was up-to-date.
The first focused run exposed two explicit-parser regressions; both were fixed
and the nine focused tests and full module subsequently passed. No external
database or Docker test execution, public API change, or manual generated-file
change was performed.

Routine argument type recreation (LUW 11.1 and later): both argument readers
retain the resolved type schema/module/name, length/scale, code page, declared
string units and locator flag in Schema specifics. Native SQL function and
procedure creation reuses the distinct-type/variable type renderer for built-in
arguments, and quotes each resolved user-type identifier separately. For example,
catalog byte length 20 with declared length 5 CODEUNITS32 recreates as
`VARCHAR(5 CODEUNITS32)`, while a user type named VARCHAR remains qualified.
Schema XML retains these details. No catalog queries were added and legacy
reader resources are unchanged. This change covers input/output arguments;
return-type support is described above. The compatibility-mode PL/SQL renderer
remains separate follow-up work. Locator arguments require complete routine definitions.
SQL input argument DEFAULT expressions are now emitted; output/inout defaults
and defaults on RETURNS ROW functions are rejected instead of being omitted.
The modeled DEFAULT path is enabled on LUW 11.1 and later; use complete DDL for
older versions. Complete routine definitions remain authoritative.
References: IBM [routine parameter catalog](https://www.ibm.com/docs/ja/db2/12.1.x?topic=views-syscatroutineparms)
and [CREATE PROCEDURE SQL](https://www.ibm.com/docs/en/db2/11.1?topic=statements-create-procedure-sql).
Validation: Java 21, `./gradlew.bat :sqlapp-core-db2:test
:sqlapp-core-dialect-test:compileDockerTestJava --console=plain` succeeded:
207 DB2 unit tests, zero failures; Docker test compilation was up-to-date.
An initial test compilation used an incorrect registry accessor, which was fixed
before the focused and complete test runs. No real database or Docker tests ran.

Routine argument identity follow-up: function and procedure argument readers
retain catalog SPECIFIC names literally, including dots and embedded quotes,
without changing the owning schema. This applies to legacy and modern Db2 LUW
readers without changing catalog SQL or public APIs. Regression coverage also
checks 20 overloads with 40 arguments using one query per routine kind.
Validation: Java 21, `./gradlew.bat :sqlapp-core-db2:test --console=plain`:
202 tests, zero failures. No external database was accessed.

This work strengthens the ordinary Schema-model path in `sqlapp-core-db2`.
It targets Db2 LUW, not Db2 for z/OS or Db2 for i. Existing version resolution
from the legacy dialect through 9.1/9.5/9.7/9.8, 10.1/10.5, 11.1/11.5/11.5.5 and
12.1/12.1.2/12.1.5 is retained. It does not claim complete PostgreSQL feature
parity or live-database certification.
