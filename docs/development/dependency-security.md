# Core dependency security review

Reviewed on 2026-12-16 for the development version 0.94.0, starting from the
[published 0.92.0 dependency list](https://repo.maven.apache.org/maven2/com/sqlapp/sqlapp-core/0.92.0/sqlapp-core-0.92.0.pom).
The MvnRepository version page could not be retrieved because of its access
challenge. Findings were checked against the [OSV API](https://api.osv.dev/v1/querybatch)
using Maven package coordinates and resolved versions, including transitive
dependencies, rather than assuming that current direct dependencies were safe.

| Library | Previous resolved version | Selected version |
| --- | --- | --- |
| Hadoop common / MapReduce client | 3.4.2 | 3.4.3 |
| Log4j API / core / JCL | 2.26.0 | 2.26.1 |
| Jackson 3 core / databind / data formats | 3.1.3 | 3.1.10 |
| Jackson 2 core / databind / JAX-RS / JAXB modules | 2.14.3 | 2.21.10 |
| Netty family | 4.1.118.Final | 4.1.142.Final |
| Guava | 27.1-jre | 33.8.0-jre |
| Commons Configuration | 2.10.1 | 2.15.1 |
| Nimbus JOSE+JWT | 9.37.2 | 10.11.1 |
| ZooKeeper / Jute | 3.8.4 | 3.8.8 |
| Bouncy Castle provider | 1.78.1 | 1.87 |
| Kerby family | 2.0.3 | 2.1.2 |
| Snappy Java | 1.1.10.7 | 1.1.10.12 |
| Aircompressor | 2.0.2 | 2.0.3 |
| Apache POI / OOXML / scratchpad | 5.5.1 | 6.0.1 |

POI was subsequently updated in both core and command to the
[6.0.1 release](https://poi.apache.org/changes.html), including robustness fixes
not necessarily classified as CVEs. The 5.5.1 artifacts themselves had no OSV
matches when checked. POI 6 removes deprecated APIs; see the
[upgrade note](../upgrading.md#apache-poi-6). sqlapp does not use `DataFormatter`,
whose formula-cache default changed in POI 6, and its existing XLS/XLSX tests
explicitly verify formula evaluation with stale cached results.

Hadoop is updated on the existing 3.4 branch. Its release alone does not fix all
transitive findings. Netty and Jackson 2 BOMs align Gradle resolution; explicit
runtime dependencies also carry the security versions into the Maven POM.
Maven applications do not inherit a transitive library's dependency management.
Keep the direct Netty dependencies before Hadoop so that Maven's equal-depth
dependency mediation selects the updated family from `netty-all`.
These libraries were already brought in transitively; no new sqlapp module
dependency is introduced. Jackson 2 remains necessary for Hadoop alongside
sqlapp's Jackson 3 API.

Jetty 9.4 HTTP and WebSocket libraries are excluded from both Hadoop entry
points. They are unnecessary for sqlapp's local Parquet reads and writes using
`PlainParquetConfiguration`, `LocalInputFile` and `LocalOutputFile`. Jetty 9.4
has no public Maven Central fix for all reported issues, including
[HTTP Authority/Host mismatch](https://osv.dev/vulnerability/GHSA-7p3p-8qv8-m2vh).
ZooKeeper's newly introduced Logback backend is excluded because sqlapp already
uses Log4j; retaining it introduced additional Logback findings.

There is no sqlapp Java API, Schema XML or configuration change. Applications
that previously borrowed Jetty or Logback from sqlapp's transitive classpath
must declare their own supported dependencies. Running Hadoop HTTP services,
YARN or a ZooKeeper server through sqlapp is outside the tested local Parquet
path. Native library and vendor integration behavior is not established by
an offline test or a package vulnerability scan.

## Verification scope

The final resolved `sqlapp-core:runtimeClasspath` contained 147 Maven components
(including BOMs). The OSV batch response reported no matching advisories on the
review date. This is a database snapshot, not a guarantee against future or
unreported vulnerabilities. Test-only dependencies, other modules' independent
dependencies and shaded classes inside third-party JARs were not separately
audited. Consumer applications can override these versions and should scan
their own resolved graph.

After the POI 6.0.1 update, both runtime graphs were scanned again: core had
147 components and command had 155, with zero OSV matches in either graph.
POI's transitive XMLBeans resolved to 5.4.1, Commons IO to 2.22.0, Commons Codec
to 1.23.0 and Commons Collections to 4.6.0. All four POI artifacts, including
`poi-ooxml-lite`, resolved to 6.0.1.

The focused Parquet / JSON / YAML tests passed (18 tests):

```powershell
.\gradlew.bat -g .gradle :sqlapp-core:test `
  --tests com.sqlapp.data.schemas.rowiterator.ParquetTableIOTest `
  --tests com.sqlapp.util.JsonUtilsTest `
  --tests com.sqlapp.util.JsonConverterTest `
  --tests com.sqlapp.util.YamlConverterTest
```

POM and Gradle module metadata generation were exercised. The existing Javadoc
task reports errors with its configured exclusions and `failOnError=false`;
successful Gradle completion does not establish successful Javadoc generation.
No artifacts were published and no external database was used.

The full core suite completed with 2,630 tests, zero failures/errors and one
skipped test (`CachedScriptEvaluatorTest.testGetEvalExecutor`). The command
Parquet/YAML tests completed with eight tests and zero failures/errors:

```powershell
.\gradlew.bat -g .gradle :sqlapp-core:test
.\gradlew.bat -g .gradle :sqlapp-command:test `
  --tests com.sqlapp.data.db.command.export.ParquetCommandsTest `
  --tests com.sqlapp.data.db.command.export.YamlTest
.\gradlew.bat -g .gradle :sqlapp-core:generatePomFileForMavenJavaPublication `
  :sqlapp-core:generateMetadataFileForMavenJavaPublication
```

The generated POM was inspected for direct security versions and exclusions.
A Maven CLI consumer build, the full command/plugin suites and external database
tests were not run. Generated build artifacts are not committed. This internal
review note has no Japanese translation.

## POI 6 follow-up validation

The focused Excel suite passed 22 tests. The full core suite was then rerun:
2,630 tests, zero failures/errors, one skip. Command file reading/conversion,
dictionary and generator tests completed with 158 tests, zero failures/errors
and three skips (`GeneratorBulkInsertServerTest`, requiring an external server).
Production and test Java sources compiled without POI API adaptations.

```powershell
.\gradlew.bat -g .gradle :sqlapp-core:test --tests '*Excel*'
.\gradlew.bat -g .gradle :sqlapp-core:test :sqlapp-command:test `
  --tests '*TableFileReaderTest' --tests '*ImportFileReadingTest' `
  --tests '*ConvertDataCommandTest' --tests '*UpdateDictionariesCommandTest' `
  --tests '*Generator*'
```

The English/Japanese upgrade notes were updated and their semantic parity was
reviewed before refreshing only the upgrade page's source hash. The translation
check reported one missing translation (this review note) and zero stale/invalid
translations. `npm --prefix site test` passed five tests and failed the existing
`demo-tabs.test.mjs` test: it expects jQuery hash-navigation code in
`basicDetailLayout.html`, whereas the current template no longer contains that
code. Those files were not changed for the POI update. The full command/plugin
suites, site production build and external database tests were not run.
