package com.sqlapp.build

import java.nio.file.Files
import java.security.MessageDigest
import java.util.zip.ZipFile

/** Builds offline notices only for the exact artifacts whose legal material was reviewed. */
class LicenseBundle {
    static String sha256(byte[] bytes) {
        MessageDigest.getInstance('SHA-256').digest(bytes).encodeHex().toString()
    }

    static String sha256(File file) {
        def digest = MessageDigest.getInstance('SHA-256')
        file.withInputStream { stream ->
            byte[] buffer = new byte[65536]
            int count
            while ((count = stream.read(buffer)) != -1) digest.update(buffer, 0, count)
        }
        digest.digest().encodeHex().toString()
    }

    static File child(File root, String path) {
        if (!path || path.contains('\\') || path.startsWith('/') || path.contains(':')
                || path.split('/').any { it == '..' || it == '.' || !it }) {
            throw new IllegalStateException("Invalid license document path: ${path}")
        }
        def target = new File(root, path).canonicalFile
        if (!target.toPath().startsWith(root.canonicalFile.toPath())) {
            throw new IllegalStateException("License document escapes its directory: ${path}")
        }
        target
    }

    static Map<String, byte[]> thirdParty(Map registry, List<Map> artifacts, File legalRoot) {
        if (registry.schemaVersion != 1) throw new IllegalStateException('Unsupported license registry version.')
        Map<String, Map> components = [:]
        registry.components.each { component ->
            if (!component.id || components.put(component.id, component) != null) {
                throw new IllegalStateException("Duplicate or empty license component: ${component.id}")
            }
        }
        def actualIds = artifacts.collect { it.id }
        if (actualIds.size() != actualIds.toSet().size() || actualIds.toSet() != components.keySet()) {
            throw new IllegalStateException('Runtime dependencies differ from legal/third-party.json. '
                    + "Unreviewed: ${actualIds.toSet() - components.keySet()}; "
                    + "no longer shipped: ${components.keySet() - actualIds.toSet()}. "
                    + 'Run thirdPartyLicenseInventory and review the matching release notices before updating the registry.')
        }
        Map<String, byte[]> result = new TreeMap<>()
        def index = new StringBuilder('Third-party software distributed with sqlapp-swing\n'
                + '======================================================\n\n'
                + 'These components retain their own licenses; sqlapp\'s LGPL does not replace them.\n'
                + 'Original JARs remain intact. Embedded notices are also reproduced below.\n'
                + 'Declared licenses are reproduced from upstream metadata; multiple names do not imply an AND condition.\n'
                + 'Source links identify upstream releases; this bundle contains notices, not complete corresponding source.\n\n')
        artifacts.sort { it.id }.each { artifact ->
            def component = components[artifact.id]
            if (artifact.file.name != component.file || sha256(artifact.file as File) != component.sha256) {
                throw new IllegalStateException("Changed runtime artifact requires license review: ${artifact.id}")
            }
            if (!component.licenses || component.licenses.any { !it.name }
                    || (!component.embedded && !component.documents) || !component.source || !component.pom) {
                throw new IllegalStateException("Incomplete license review: ${artifact.id}")
            }
            index.append("${component.id}\nJAR: ${component.file}\nSHA-256: ${component.sha256}\n")
            index.append('Declared licenses: ').append(component.licenses.collect { it.name }.join('; ')).append('\n')
            index.append("POM: ${component.pom}\nUpstream source: ${component.source}\n")
            new ZipFile(artifact.file as File).withCloseable { zip ->
                component.embedded.each { notice ->
                    def entry = zip.getEntry(notice.path)
                    if (entry == null || entry.directory) {
                        throw new IllegalStateException("Missing embedded notice ${notice.path}: ${component.id}")
                    }
                    def content = zip.getInputStream(entry).withCloseable { it.bytes }
                    if (!content.length || sha256(content) != notice.sha256) {
                        throw new IllegalStateException("Changed embedded notice ${notice.path}: ${component.id}")
                    }
                    def path = "embedded/${component.file}/${notice.path}".toString()
                    child(legalRoot, path)
                    result[path] = content
                    index.append("Embedded notice: ${path}\n")
                }
            }
            component.documents.each { String path ->
                def document = registry.documents[path]
                def source = child(legalRoot, path)
                if (!document?.source || !source.isFile() || !source.length() || sha256(source) != document.sha256) {
                    throw new IllegalStateException("Missing or changed supplemental notice: ${path}")
                }
                result[path] = source.bytes
                index.append("Supplemental notice: ${path}\n  From: ${document.source}\n")
            }
            index.append('\n')
        }
        result['THIRD-PARTY-NOTICES.txt'] = index.toString().getBytes('UTF-8')
        result
    }

    /** Keep the vendor's root notices as well as every module's legal directory. */
    static Map<String, byte[]> javaRuntime(File jdk) {
        def legal = new File(jdk, 'legal')
        if (!new File(legal, 'java.base/LICENSE').isFile() || !new File(jdk, 'release').isFile()) {
            throw new IllegalStateException('The selected packaging JDK is missing legal/java.base/LICENSE or release.')
        }
        Map<String, byte[]> result = new TreeMap<>()
        legal.eachFileRecurse { file ->
            if (file.isFile()) {
                def path = jdk.toPath().relativize(file.toPath()).toString().replace('\\', '/')
                if (!file.length()) throw new IllegalStateException("Empty JDK notice: ${path}")
                result[path] = file.bytes
            }
        }
        jdk.eachFile { file ->
            if (file.isFile() && (file.name == 'release' || file.name == 'README.md'
                    || file.name ==~ /(?i)(LICENSE.*|LICENCE.*|NOTICE.*|COPYING.*|COPYRIGHT.*|ASSEMBLY_EXCEPTION|ADDITIONAL_LICENSE_INFO|THIRD.?PARTY.*)/)) {
                result[file.name] = file.bytes
            }
        }
        result
    }

    static void write(File directory, Map<String, byte[]> expected) {
        expected.each { path, content ->
            def file = child(directory, path)
            Files.createDirectories(file.parentFile.toPath())
            Files.write(file.toPath(), content)
        }
    }

    static void verify(File directory, Map<String, byte[]> expected) {
        expected.each { path, content ->
            def file = child(directory, path)
            if (!file.isFile() || !Arrays.equals(file.bytes, content)) {
                throw new IllegalStateException("Missing or changed packaged notice: ${path}")
            }
        }
    }
}
