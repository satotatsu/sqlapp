# HiRDB V01/V02 environment validation

This runbook separates implemented, document-tested behavior from execution that
requires another licensed/runtime environment. It targets **HiRDB Version 10**.
Only the Windows V10 10-00 trial with its supplied JDBC driver is currently available;
XML/IXXML registration has been observed there. Do not infer another provider,
revision, operating system, UTF-8 server or HA license from that result.

V01/V02 environment work is **deferred at the maintainer's request**. Ordinary
regression work continues independently; see [STABILITY-REVIEW.md](STABILITY-REVIEW.md).

## Implemented entry point and evidence boundaries

```java
var result = ((HiRDB) dialect).assessEnvironment(connection, canonicalSchema);
result.providers();              // Qualified type, required/observed D or I, version
result.registrationsSatisfied(); // Registration only, never a readiness guarantee
result.manualChecks();           // Runtime, charset, licensing and source checks
```

The assessment reads JDBC product/driver versions and at most one SQL_PLUGINS
query for all required types/indexes. It performs no DDL, process launch, library
loading, registration or configuration changes. Missing and wrong-kind providers
remain explicit failed registration requirements. Duplicate registrations and
unqualified generic types fail rather than being guessed. MASTER.XML and ordinary
MASTER.IXXML indexes are inferred from SQLXML/Xml models; partial XML indexes do
not require an IXXML registration. Custom providers require their canonical
hirdb.UDT_OWNER/UDT_NAME or INDEX_TYPE_OWNER/INDEX_TYPE_NAME. Registration can be
satisfied while execution is still unverified.

Routine metadata now preserves language, class, external name, parameter style,
JAR name and dynamic-result count where reported. Type-member metadata retains
external language/name/style in hirdb.EXTERNAL_METHOD.<ordinal>.*. Full executable
CREATE source remains authoritative; these supplemental fields do not synthesize
or rewrite an external signature. Routine reads stay one query per requested set;
member type reads use the existing two batched queries. These catalog fields are
present on the available 10-00 server. Missing supplemental routine fields do not
make an unavailable runtime appear validated.

Offline fixtures test Java/C function and Java procedure source replay, external
member declarations, batched provider discovery, missing/wrong providers, UTF16
byte boundaries and the documented 2..16 RANGE split/merge limit. They do not
compile/load provider binaries, call an external routine or execute HA changes.

## Record each environment before changing it

Use a separate disposable instance for each profile below. Record:

- Product revision and patch, OS, architecture/bitness, server topology and options.
- JDBC driver product/version and file hash; project tests run on Java 25, which
  does **not** establish support for Java 25 inside a HiRDB server.
- Actual server character code (sjis, utf8 or utf8_ivs), client settings, metadata
  source decoding and XML byte encoding. These are different settings.
- Licensed options, provider/runtime versions, supported compiler/JDK and native
  library dependencies from the matching vendor support matrix.
- Dedicated schema, disposable RD areas, reserved object names, original catalog
  inventory, administrative contact and restore procedure.

Use a credential mechanism approved for that environment; do not commit passwords
or place them in command arguments, transcript examples or generated artifacts.
Archive commands, exit codes, catalog snapshots, row/value comparisons and cleanup
results. A skipped test or a CREATE-only result is not execution verification.

## V01 profile A: additional datatype/index providers

1. Obtain the provider's licensed V10-compatible distribution and installation
   manual. Verify the exact server revision, OS/bitness, dependency libraries and
   supplied definition/PIC files. XML installation does not supply another provider.
2. On the disposable instance, have its administrator install the vendor runtime
   and the matching pdplugin/system definitions exactly as that provider requires.
   Determine restart requirements from its manual; sqlapp does not edit them.
3. A DBA registers one provider using the supplied files. Windows command-reference
   section 2.82 documents the following forms; placeholders are not executable paths:

   ```text
   pdplgrgst <vendor-definition-file> <vendor-PIC-file>
   pdplgrgst -u <vendor-definition-file> <vendor-PIC-file>
   ```

   Use -u only for an explicitly selected existing non-MASTER owner. A provider
   supplying both datatype and index type must use the same owner. Preserve the
   original registration inventory; never upgrade an existing provider just to test.
4. Read SQL_PLUGINS and run assessEnvironment against a canonical test schema.
   Confirm owner/name, D/I kind and version, including a missing-provider negative
   case in the model. Check actual privileges and dependent function availability.
5. Create a dedicated table and provider index through the dialect. Read metadata,
   regenerate CREATE source, recreate under another dedicated identity and compare
   types, index descriptions and RD-area placement. Insert NULL, boundary and vendor
   example values; execute the provider's actual query/index operation and compare
   results with its documented expected output.
6. For FIX HASH, provide the vendor's exact unload/reload functions using paired
   hirdb.REBALANCE_UNLOAD_FUNCTION / RELOAD_FUNCTION. Verify a lossless round trip
   independently before rebalancing. sqlapp does not guess opaque binary codecs;
   native DAT loading of generic provider indexes remains explicitly unsupported.
7. Drop dedicated indexes/tables/routines and verify no references remain. Only for
   a provider installed solely for this profile, its owner/DBA may unregister it:

   ```text
   pdplgrgst -d <vendor-definition-file> <vendor-PIC-file>
   ```

   Retain -u when that registration used -u. Remove vendor files/system definitions
   only after the vendor's dependency and restart procedure. Do not unregister the
   shared XML provider or delete shared libraries as test cleanup.

## V01 profile B: external Java and C routines

### Java

1. Install the JDK/runtime explicitly supported by this server revision, and
   configure pd_java_archive_directory and other required Java server definitions
   using the matching HiRDB setup manual. Use a disposable instance and record
   whether restart is required. Compile fixtures for that server JVM, separately
   from the project's Java 25 build.
2. Build a uniquely named JAR containing a public class with public static methods.
   Start with an INTEGER-returning no-argument method returning 7, and a void
   no-argument procedure. Add nullable boxed input/output and documented exception
   cases only after checking V10's SQL/Java mapping. Do not use arbitrary native code.
3. The administrator lists existing archives, registers only the new dedicated JAR
   and lists again. Windows single-server syntax is:

   ```text
   pdjarsync -L
   pdjarsync -I -u <TEST_OWNER> -f <dedicated-JAR-file>
   pdjarsync -L -u <TEST_OWNER>
   ```

   -I requires -u and -f. MASTER/HiRDB are not permitted archive owners. The
   parallel-server host distribution procedure (-x/-S) requires its own topology
   validation. INSTALL JAR is embedded-language syntax; do not send it through an
   ordinary JDBC Statement assuming it is general SQL.
4. Define dedicated FUNCTION/PROCEDURE objects using LANGUAGE JAVA,
   PARAMETER STYLE JAVA and EXTERNAL NAME 'jar-file:package.Class.method(signature)'.
   The SQL name contains the JAR basename, not a path. Explicit function signatures
   require a return type; procedure signatures use void or omit returns. For example,
   a tested runtime fixture named example.Probe.one can be defined as:

   ```sql
   CREATE FUNCTION TEST_OWNER.SQLAPP_HIRDB_JAVA_ONE()
     RETURNS INTEGER LANGUAGE JAVA
     EXTERNAL NAME 'sqlapp-probe.jar:example.Probe.one() returns int'
     PARAMETER STYLE JAVA
   ```

   Replace TEST_OWNER and supply the matching compiled JAR first. This is a
   document-based template, not an executed installation on the current trial.
5. Invoke the function/procedure using the server's documented SELECT/CALL forms;
   assert 7, procedure completion, NULL behavior, errors and any declared result sets.
   Read with the dialect, compare execution metadata, drop/recreate from definition
   and repeat invocation. Verify denied execution with a dedicated limited user.
6. Drop every dedicated dependent routine/type first. Remove only this archive with
   pdjarsync -D -u <TEST_OWNER> -f <dedicated-JAR-file>; list and verify absence.
   Do not use -R to overwrite an unrelated archive.

### C

1. Obtain the matching HiRDB UAP SDK/header files, supported native compiler and
   library registration/deployment procedure for the chosen OS and bitness.
2. Implement the vendor's minimal RDSQL function/procedure sample, including its
   exact argument/return indicators, SQLSTATE/error conventions and calling ABI.
   Build a uniquely named DLL/shared library with no external side effects. A
   generic C int-returning function is not a substitute for the RDSQL ABI.
3. Deploy/register through the matching INSTALL CLIB/native deployment procedure
   from that SDK, with the administrator's rollback inventory. Do not reuse Windows
   deployment commands on UNIX. sqlapp does not install or load the library.
4. Define LANGUAGE C / PARAMETER STYLE RDSQL routines using the documented
   'library-file-name!function_identifier' external name (basename only). Replay
   their complete CREATE source through sqlapp; test integer/NULL/error boundaries
   and denied access before expanding the type matrix. C's parameter restrictions
   include BINARY/BLOB/abstract types; do not claim generic UDT or BLOB C binding.
5. Exercise external member routines only with SDK-supported declarations. Read
   type/member metadata in batches, recreate and invoke the member. Remove dependent
   objects before unregistering/removing the dedicated library. Preserve shared files.

## V02 profile A: UTF-8/IVS UTF-8 server and UTF16 columns

1. Provision a separate V10 instance with the vendor-supported utf8 or utf8_ivs
   server character code. Do not convert/reconfigure the existing SJIS trial in place.
2. Use its matching driver and dedicated RD areas. Create modeled CHAR/VARCHAR
   columns with CHARACTER SET MASTER.UTF16 and explicit **byte** lengths. UTF16
   is not an alternative national-character type. EBCDIK belongs to the SJIS profile.
3. Read metadata, recreate tables, bind/read JDBC strings and compare code points,
   NULLs, supplementary characters and applicable IVS sequences. Check 8-byte
   '漢字🙂' fits length 8 and is rejected for length 6. CHAR padding and VARCHAR
   length must be checked separately. Confirm actual driver behavior; an offline
   encoder test is not JDBC UTF16 verification.
4. prepareNativeLoad with StandardCharsets.UTF_8 writes the ordinary UTF-8 extended
   DAT input. pdload converts that input to the destination CHARACTER SET; preflight
   checks UTF16BE destination byte length. Run pdload only on the dedicated table,
   compare JDBC values/lengths and verify rollback-on-data-error in its utility log.
   Include arrays, quotes, NULLs, unmappable/invalid surrogate cases and overlength.
5. The package writer still requires ASCII-compatible DAT input. Passing UTF_16BE
   or UTF_16LE as the whole-file charset is rejected; automatic UTF16 DAT source
   charset controls and binary-input charset conversion are not implemented.
   Decode an external UTF16 source explicitly and provide canonical string rows
   for UTF-8 DAT preparation instead. Keep XML byte encoding explicit as well.
6. Drop test objects, verify the catalog and remove only unreferenced dedicated
   storage using the instance's documented administrator procedure.

## V02 profile B: Advanced High Availability RANGE execution

1. Obtain a V10 environment licensed for Advanced High Availability and confirm the
   option with its administrator. Successfully creating an ordinary RANGE table
   proves no license for CHANGE RDAREA. Use disposable RD areas and verify backups
   and log capacity before data-changing work.
2. Start with a scalar INTEGER range key and two partitions. Obtain canonical
   original/target models and planRangePartitionChange. Review sql, purgedRdAreas,
   destinationRdAreas and both dependent-area lists. The plan requires HA and data
   reload; it never executes the change. Abstract-type columns, HASH-axis changes
   and simultaneous logical/physical changes remain explicitly unsupported.
3. Insert below/on/above each boundary, NULL where allowed, and the MAX tail. Export
   affected rows before CHANGE RDAREA; retain counts and independently verified
   complete values/fingerprints. Stop if the export or restore rehearsal fails.
4. Execute the reviewed split and reload affected data. Verify unchanged outside
   partitions, all values, boundary routing, uniqueness and dependent index/PK/LOB
   placement. Repeat merge and MAX-tail cases, then the documented 16-way limit.
   The offline 17-way rejection test does not justify executing an unsupported form.
5. Add supported multidimensional RANGE/dependent layouts only after the simple
   case passes; the planner must resolve one changed RANGE axis. Record actual
   supported topology/version boundaries. HA failover/recovery testing requires a
   separate approved plan and is not covered by a successful partition SQL command.
6. Drop dedicated objects and verify that test areas are unreferenced before an
   administrator closes/removes them. Preserve exported data until cleanup is proven.

## V02 profile C: other V10 revisions and operating systems

Run the same metadata/DDL/recreation suite against available 10-00, 10-04, 10-08,
10-09 revisions and each supported OS/driver combination. These are candidate
matrix entries, not compatibility claims for installed environments. The resolver
continues to select V10 only (unknown major is handled conservatively); it does
not add V9/V11 support. Introduce a version-specific reader subclass only when an
actual catalog/syntax difference has evidence. Record missing fields and query
counts, quoted/case/non-ASCII identities, source decoding, timezone/intervals,
LOB/array transport, native utility paths/exit codes and privilege boundaries.
Do not silently skip a failing catalog or reinterpret its values as another version.

## Repeatable verification and acceptance

Offline tests need no HiRDB driver or database:

```powershell
.\gradlew.bat :sqlapp-core-hirdb:test --tests '*HiRDBEnvironmentAssessmentTest' --tests '*HiRDBDocumentedEnvironmentTest'
.\gradlew.bat :sqlapp-core-hirdb:check
```

For the existing XML-enabled trial, supply an approved local driver path and
HIRDB_JDBC_URL / HIRDB_USER / HIRDB_PASSWORD / HIRDB_SCHEMA through the process
credential/environment mechanism. This selected integration test performs SELECT
and JDBC metadata reads only; the assessment's table model is not created:

```powershell
.\gradlew.bat :sqlapp-core-hirdb:hirdbIntegrationTest -PhirdbDriverJar=<local-driver-jar> --tests '*HiRDBIntegrationTest.assessesXmlProviderRegistrationsWithoutChangingTheServer'
```

The external-runtime, UTF16-native and licensed-HA steps above are **manual
acceptance procedures**, not integration tests already run by that command.
For each new environment archive its exact commands, assertions, outcomes and
cleanup inventory before changing a V01/V02 status to execution-verified.

### Existing cleanup exception

USER1.SQLAPP_HIRDB_ATTRIBUTES remains a populated permanent INSERT ONLY table
with no expiry in shared RDINDX10. No documented safe table-only deletion route
has been established. Preserve that table/area and existing tutorial indexes;
never initialize/remove shared RDINDX10 or attempt dictionary/file edits. The
unsent vendor-support inquiry and evidence are tracked in BACKLOG.md. This
runbook does not resolve that earlier incident or claim complete cleanup.

## Current recorded execution

The V01/V02 continuation ran 168 offline module tests and four selected live
regressions with zero failures/errors/skips. The live prerequisite assessment
observed server and driver 10-00, MASTER.XML (_phdxml, D) and MASTER.IXXML
(_phjxml, I). SQL functions, procedures and a SQL member function recreated and
executed successfully. These results do not validate Java/C external execution.

No additional provider/runtime was installed and no system configuration, storage
or restart was changed. Final catalog verification found only the known retained
ATTRIBUTES table/row among dedicated tables, with no new routines/types remaining.
See BACKLOG.md for commands, artifact paths and the exact outstanding boundaries.

## Sources

- [V10 SQL Reference](https://itpfdoc.hitachi.co.jp/manuals/3020/3020656190/B0656190.PDF):
  CHARACTER SET, external Java/C routine names and mapping, CREATE FUNCTION /
  PROCEDURE / TYPE, CHANGE RDAREA and embedded INSTALL JAR/CLIB.
- [V10 Windows Command Reference](https://itpfdoc.hitachi.co.jp/manuals/3020/3020655980/B0655980.PDF):
  pdjarsync (2.42), pdplgrgst (2.82), pdload extended DAT charset conversion (5.1.4).

Use the matching revision/platform setup and provider manuals for installation;
Windows commands and these references do not establish UNIX binary compatibility.
