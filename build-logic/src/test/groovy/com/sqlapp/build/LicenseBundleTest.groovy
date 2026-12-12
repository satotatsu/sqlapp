package com.sqlapp.build

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

import static org.junit.jupiter.api.Assertions.*

class LicenseBundleTest {
    @TempDir
    File temporary

    private Map fixture() {
        def jar = new File(temporary, 'example-1.jar')
        new ZipOutputStream(new FileOutputStream(jar)).withCloseable { zip ->
            zip.putNextEntry(new ZipEntry('META-INF/LICENSE'))
            zip.write('Original embedded license'.getBytes('UTF-8'))
            zip.closeEntry()
        }
        def notice = new File(temporary, 'supplemental/NOTICE')
        notice.parentFile.mkdirs()
        notice.setText('Copyright original contributor', 'UTF-8')
        def registry = [schemaVersion: 1, documents: [
                'supplemental/NOTICE': [source: 'https://example.org/tag/NOTICE', sha256: LicenseBundle.sha256(notice)]
        ], components: [[id: 'example:library:1:windows', file: jar.name, sha256: LicenseBundle.sha256(jar),
                         licenses: [[name: 'MIT']], pom: 'https://example.org/pom.xml', source: 'https://example.org/source.zip',
                         embedded: [[path: 'META-INF/LICENSE', sha256: LicenseBundle.sha256('Original embedded license'.bytes)]],
                         documents: ['supplemental/NOTICE']]]]
        [registry: registry, artifacts: [[id: 'example:library:1:windows', file: jar]]]
    }

    private Map<String, byte[]> bundle(Map fixture) {
        LicenseBundle.thirdParty(fixture.registry, fixture.artifacts, temporary)
    }

    @Test
    void preservesNoticesAndRejectsMissingOrChangedPackagedContent() {
        def f = fixture()
        def expected = bundle(f)
        def packaged = new File(temporary, 'packaged')
        LicenseBundle.write(packaged, expected)
        LicenseBundle.verify(packaged, expected)
        assertTrue(new File(packaged, 'THIRD-PARTY-NOTICES.txt').getText('UTF-8').contains('example:library:1:windows'))
        def notice = new File(packaged, 'supplemental/NOTICE')
        notice.text = 'Changed copyright notice'
        assertThrows(IllegalStateException) { LicenseBundle.verify(packaged, expected) }
        assertTrue(notice.delete())
        assertThrows(IllegalStateException) { LicenseBundle.verify(packaged, expected) }
    }

    @Test
    void rejectsUnreviewedVersionsClassifiersAndRemovedDependencies() {
        def f = fixture()
        f.artifacts[0].id = 'example:library:2:windows'
        assertThrows(IllegalStateException) { bundle(f) }
        f.artifacts[0].id = 'example:library:1:linux'
        assertThrows(IllegalStateException) { bundle(f) }
        f.artifacts.clear()
        assertThrows(IllegalStateException) { bundle(f) }
    }

    @Test
    void rejectsReplacedBinaryAndDuplicateReview() {
        def f = fixture()
        (f.artifacts[0].file as File).append('Changed binary')
        assertThrows(IllegalStateException) { bundle(f) }
        f.registry.components.add(f.registry.components[0])
        assertThrows(IllegalStateException) { bundle(f) }
    }

    @Test
    void rejectsMissingAndChangedSupplementalNotices() {
        def f = fixture()
        def notice = new File(temporary, 'supplemental/NOTICE')
        notice.text = 'Modified upstream terms'
        assertThrows(IllegalStateException) { bundle(f) }
        assertTrue(notice.delete())
        assertThrows(IllegalStateException) { bundle(f) }
    }

    @Test
    void rejectsMissingEmbeddedNoticeAndIncompleteReview() {
        def f = fixture()
        f.registry.components[0].embedded[0].path = 'META-INF/MISSING'
        assertThrows(IllegalStateException) { bundle(f) }
        f.registry.components[0].licenses.clear()
        assertThrows(IllegalStateException) { bundle(f) }
    }

    @Test
    void rejectsPathsOutsideTheNoticeDirectory() {
        ['../outside', '/absolute', 'C:/absolute', 'sub/../../outside', 'sub\\..\\outside'].each { path ->
            assertThrows(IllegalStateException) { LicenseBundle.child(temporary, path) }
        }
    }

    @Test
    void preservesSelectedJdkRootAndModuleNoticesAndRequiresBaseLicense() {
        def jdk = new File(temporary, 'jdk')
        ['release', 'LICENSE', 'ASSEMBLY_EXCEPTION', 'ADDITIONAL_LICENSE_INFO',
         'legal/java.base/LICENSE', 'legal/java.base/vendor-NOTICE', 'legal/java.sql/LICENSE'].each { path ->
            def file = new File(jdk, path)
            file.parentFile.mkdirs()
            file.setText("Original ${path}", 'UTF-8')
        }
        def expected = LicenseBundle.javaRuntime(jdk)
        assertEquals(7, expected.size())
        def packaged = new File(temporary, 'packaged-jdk')
        LicenseBundle.write(packaged, expected)
        LicenseBundle.verify(packaged, expected)
        new File(packaged, 'ASSEMBLY_EXCEPTION').text = 'Changed exception'
        assertThrows(IllegalStateException) { LicenseBundle.verify(packaged, expected) }
        assertTrue(new File(jdk, 'legal/java.base/LICENSE').delete())
        assertThrows(IllegalStateException) { LicenseBundle.javaRuntime(jdk) }
    }
}
