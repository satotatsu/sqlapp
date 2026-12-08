# Desktop distribution notices

`third-party.json` records the 182 external runtime artifacts reviewed for the
current desktop dependency graph, including native classifiers. sqlapp project
JARs use the repository's own `LICENSE.txt`, `COPYING` and `COPYING.LESSER`.
Each external artifact is identified by Maven coordinates, filename and SHA-256.
The registry also records its upstream license declarations, source location,
embedded notices and supplemental documents with their original source URLs and
SHA-256 values. Multiple declared licenses retain their upstream meaning; this
list does not relicense those components under sqlapp's LGPL.

The review used each version's Maven POM (including inherited declarations),
binary and source JARs, and the upstream documents referenced in the registry.
In particular:

- Netty's `NOTICE.txt` references the additional files in its `license/`
  directory. Those files are included together, including the notices for
  modified or embedded code.
- ICU's release license includes its Unicode and third-party notices.
- Eclipse ELK, EMF and Xtext `about.html`/source notices are supplemented with
  the appropriate EPL 1.0 or 2.0 text. JTS's own dual-license and third-party
  notices are retained separately.
- GeoLatte's source headers specify LGPL v3 or later; both LGPL v3 and GPL v3
  texts are included, in addition to its embedded spatial-data notice.
- MySQL Connector/J's embedded license, including its Universal FOSS Exception,
  is retained. Jersey and JAXB retain their CDDL/GPL and Classpath Exception
  notices. JSP/JAX-RS APIs retain CDDL 1.0 rather than being inferred to use a
  newer license from their other dependencies.
- Native Zstandard and Snappy notices are included, along with the GCC runtime
  exception referenced by Snappy. The native libraries remain in their original
  JARs.
- Supplementary attribution files retain distinct copyright/license comments
  from the matching Maven source JAR, with the source-file reference for each.
  They contain notices, not application source code.

For archived Jersey 1.19.4, whose upstream repository has no corresponding
release tag, the archived legal documents are pinned to the revision recorded
in the registry and checked against the release POM and source headers. All
other supplemental provenance is recorded per file as well; a URL alone is
never substituted for a required license text.

## Build and verify

From the repository root:

```powershell
.\gradlew.bat :sqlapp-swing:verifyDistributionLicenses
.\gradlew.bat :sqlapp-swing:verifyDesktopImage
.\gradlew.bat -p build-logic test --tests com.sqlapp.build.LicenseBundleTest
```

`generateThirdPartyNotices` checks the complete external runtime artifact set
against the registry and validates every JAR, embedded notice and supplemental
file hash. It generates `legal/third-party/THIRD-PARTY-NOTICES.txt`, the registry,
and the referenced offline documents in `installDist`, `distZip` and `distTar`.
Windows packages inherit the same material. Builds do not download legal texts.
The verification compares the installed and packaged notices byte for byte.

Windows packages additionally include `app/legal/java`: root license/exception
files, `release`, and every file under `legal/` from the actual Java 25 toolchain
selected for packaging. `desktopRuntime` and `verifyDesktopImage` also check
that the linked and packaged runtime's module notices match that JDK. The
vendor's root notices are preserved even if `jlink` only copies module notices.
The Java-required distributions do not ship a JDK and therefore omit this JDK
notice bundle.

## Dependency updates

1. Run `:sqlapp-swing:thirdPartyLicenseInventory`. The report is written to
   `sqlapp-swing/build/reports/licenses/runtime-artifacts.json` and contains no
   local cache paths. It does **not** approve dependencies or update the registry.
2. Compare every added, removed, changed or reclassified artifact with
   `third-party.json`. Review the matching release POM, source/binary notices,
   and any notices for code embedded inside that artifact. Follow references
   such as Netty's `license/` files, not just the main license name.
3. Preserve required missing documents under `supplemental/`, record their
   provenance and hashes, and update the affected registry entries. Preserve
   upstream bytes; `.gitattributes` prevents newline conversion of these files.
4. Run the checks above and rebuild the distribution. Unknown artifacts,
   classifiers, replaced binaries and missing/changed notices fail packaging.

The `source` fields identify upstream source releases. This notice bundle does
not include complete corresponding source or create a written source offer.
For releases that require source delivery (including the chosen JDK and
copyleft dependencies), provide the matching source and required build material
alongside the binary release in accordance with those components' terms.
This file inventory does not substitute for that separate release obligation.
