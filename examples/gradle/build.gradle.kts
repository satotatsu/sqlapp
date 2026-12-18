import com.sqlapp.gradle.plugins.*
import com.sqlapp.gradle.plugins.extension.MigrationExtension
import java.nio.file.Files
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.compile.GroovyCompile
import org.gradle.api.tasks.compile.JavaCompile

plugins {
    id("com.sqlapp.db")
    id("com.diffplug.spotless") version "8.12.0"
    `java-library`
    eclipse
}

group = "com.sqlapp"

spotless {
    lineEndings = com.diffplug.spotless.LineEnding.UNIX
    kotlinGradle {
        target("build.gradle.kts", "settings.gradle.kts")
        ktfmt("0.64").kotlinlangStyle()
    }
}

val defaultEncoding = providers.gradleProperty("defaultEncoding").get()
val db = providers.gradleProperty("db").get()
val jdbcDriver = providers.gradleProperty("jdbc_driver").get()
val sqlappVersion = providers.gradleProperty("sqlappVersion").get()
val schemaLevel = providers.gradleProperty("schema_level").get()
val dataSourceFile =
    layout.projectDirectory.file(providers.gradleProperty("dataSourceProperties").get())
val lastChangeToApply = providers.gradleProperty("lastChangeToApply").get()
val targetSchemas = listOf("PUBLIC")
val changeLogTableName = "changelog"
val exportDataTargetTables = listOf("WAREHOUSES")
val generatorFormat = providers.gradleProperty("generatorFormat").getOrElse("xlsx")

if (generatorFormat !in listOf("xlsx", "yaml", "json", "toml")) {
    throw GradleException("generatorFormat must be xlsx, yaml, json or toml")
}

java {
    withJavadocJar()
    withSourcesJar()
    toolchain { languageVersion.set(JavaLanguageVersion.of(25)) }
}

tasks.withType<JavaCompile>().configureEach { options.encoding = defaultEncoding }

tasks.withType<GroovyCompile>().configureEach { groovyOptions.encoding = defaultEncoding }

repositories {
    if (providers.gradleProperty("useLocalSqlapp").orNull == "true") mavenLocal()
    mavenCentral()
}

configurations.configureEach { exclude(group = "log4j", module = "log4j") }

// Java sources of Transform tree steps (src/transform/java), compiled like the generator
// extensions in src/main/java. They are kept apart from main so that only their classes
// are part of the step fingerprints. The PostgreSQL runtime runs executeMigrationModels.
val transform: SourceSet = sourceSets.create("transform")

dependencies {
    implementation("org.codehaus.janino:janino:3.1.12")
    if (jdbcDriver.isNotEmpty()) implementation(jdbcDriver)
    implementation("com.sqlapp:sqlapp-core-$db:$sqlappVersion")
    "transformCompileOnly"("com.sqlapp:sqlapp-core:$sqlappVersion")
    "transformRuntimeOnly"("com.sqlapp:sqlapp-core-postgres:$sqlappVersion")
    "transformRuntimeOnly"("org.postgresql:postgresql:42.7.11")
}

tasks.wrapper { gradleVersion = "9.8.1" }

tasks.register<Sync>("copyLib") {
    from(configurations.runtimeClasspath)
    into(layout.projectDirectory.dir("libs"))
    // Extra files added to an output directory do not always invalidate Gradle's
    // up-to-date snapshot. Always synchronize so stale libraries are removed.
    outputs.upToDateWhen { false }
}

tasks.register<Delete>("cleanLib") { delete(layout.projectDirectory.dir("libs")) }

tasks.register("deploy") { dependsOn("copyLib") }

val testDbDirectory = layout.projectDirectory.dir("hsqltestdb")

tasks.register("mkdirTest") {
    outputs.dir(testDbDirectory)
    doLast { Files.createDirectories(testDbDirectory.asFile.toPath()) }
}

tasks.named<ExportSchemaXmlTask>("exportSchemaXml") {
    debug.set(false)
    dataSource { properties.from(dataSourceFile) }
    target.set(schemaLevel)
    outputDirectory.set(layout.projectDirectory.dir("schemas/latest"))
    outputFileName.set("$schemaLevel.xml")
    dumpRows.set(false)
    includeSchemas.addAll(targetSchemas)
    includeRowDumpTables.set(emptyList())
}

tasks.named<CountAllTableTask>("countAllTables") {
    debug.set(false)
    dataSource { properties.from(dataSourceFile) }
    includeSchemas.addAll(targetSchemas)
    outputFormatType.set("TABLE")
}

extensions.configure<MigrationExtension>("migration") {
    debug.set(true)
    dataSource { properties.from(dataSourceFile) }
    sqlDirectory.set(layout.projectDirectory.dir("src/main/sql/migration/up"))
    downSqlDirectory.set(layout.projectDirectory.dir("src/main/sql/migration/down"))
    fileDirectory.set(layout.projectDirectory.dir("src/main/resources"))
    encoding.set("UTF8")
    lastChangeNumber.set(lastChangeToApply)
    showVersionOnly.set(false)
    withSeriesNumber.set(true)
    placeholderPrefix.set("\${")
    placeholderSuffix.set("}")
    placeholders.set(true)
}

tasks.register<MigrationDownTask>("migrationDown")

tasks.register<ImportDataTask>("importData") {
    debug.set(true)
    dataSource { properties.from(dataSourceFile) }
    parameters.set(emptyMap())
    useSchemaNameDirectory.set(false)
    directory.set(layout.projectDirectory.dir("src/main/export"))
    fileDirectory.set(layout.projectDirectory.dir("src/main/resources"))
    csvEncoding.set("UTF8")
    sqlType.set("MERGE_ROW")
    placeholderPrefix.set("\${")
    placeholderSuffix.set("}")
    placeholders.set(true)
    includeSchemas.addAll(targetSchemas)
    tableOptions {
        // Setters also work with the pinned published plugin/core version.
        setCommitPerTable(true)
        setDmlBatchSize { _ -> 500 }
        setOptimisticLockColumn { it.name == "lock_version" || it.name == "version_no" }
    }
}

tasks.register<ExportDataTask>("exportData") {
    debug.set(true)
    dataSource { properties.from(dataSourceFile) }
    parameters.set(emptyMap())
    useSchemaNameDirectory.set(false)
    outputDirectory.set(layout.projectDirectory.dir("src/main/export"))
    csvEncoding.set("UTF8")
    outputFileType.set("CSV")
    includeSchemas.addAll(targetSchemas)
    includeTables.addAll(exportDataTargetTables)
}

tasks.register<ConvertDataTask>("toExcel") {
    debug.set(false)
    directory.set(layout.projectDirectory.dir("src/main/export"))
    includes.add("**/*.*")
    outputFileType.set("xlsx")
}

mapOf("toJson" to "json", "toYaml" to "yaml", "toCsv" to "csv").forEach { (taskName, format) ->
    tasks.register<ConvertDataTask>(taskName) {
        debug.set(false)
        directory.set(layout.projectDirectory.dir("src/main/export"))
        includes.add("**/*.*")
        recursive.set(false)
        sheetName.set("TABLE")
        outputFileType.set(format)
        removeOriginalFile.set(false)
        if (format == "csv") csvEncoding.set("UTF8")
    }
}

tasks.named<DiffSchemaXmlTask>("diffSchemaXml") {
    originalFile.set(layout.projectDirectory.file("schemas/baseline/$schemaLevel.xml"))
    targetFile.set(layout.projectDirectory.file("schemas/latest/$schemaLevel.xml"))
}

tasks.register<Zip>("zipHtml") {
    from("html")
    archiveAppendix.set("html")
    destinationDirectory.set(layout.projectDirectory)
}

val latestSchema = layout.projectDirectory.file("schemas/latest/$schemaLevel.xml")
val baselineSchema = layout.projectDirectory.file("schemas/baseline/$schemaLevel.xml")

tasks.register("mvSchemaXml") {
    doLast {
        Files.createDirectories(baselineSchema.asFile.toPath().parent)
        Files.move(latestSchema.asFile.toPath(), baselineSchema.asFile.toPath(), REPLACE_EXISTING)
    }
}

// diagnoseDdlRisk is available from sqlapp 0.94.0. With an older sqlappVersion the task
// does not exist and this block configures nothing.
tasks
    .matching { it.name == "diagnoseDdlRisk" }
    .configureEach {
        val ddlRisk = layout.projectDirectory.dir("src/main/ddl-risk")
        (property("beforeSchemaFile") as RegularFileProperty).set(ddlRisk.file("before.xml"))
        (property("afterSchemaFile") as RegularFileProperty).set(ddlRisk.file("after.xml"))
        (property("policyFile") as RegularFileProperty).set(ddlRisk.file("policy.yaml"))
        (property("reportFile") as RegularFileProperty).set(
            layout.buildDirectory.file("reports/ddl-risk/ddl-risk.json")
        )
        (property("markdownReportFile") as RegularFileProperty).set(
            layout.buildDirectory.file("reports/ddl-risk/ddl-risk.md")
        )
    }

tasks.named<GenerateDiffSqlTask>("generateDiffSql") {
    originalFile.set(baselineSchema)
    targetFile.set(latestSchema)
    encoding.set("UTF8")
    outputAsMultiFiles.set(false)
    withVersionDown.set(true)
    outputDirectory.set(layout.projectDirectory.dir("src/main/sql/generated"))
    outputFileExtension.set("sql")
    changeNumberStep.set(10)
    numberOfDigits.set(19)
    schemaOptions {
        setOutputCommit(false)
        isDropIfExists = true
        isCreateIfNotExists = true
        isDecorateSchemaName = false
        isSetSearchPathToSchema = true
    }
}

tasks.named<GenerateSqlTask>("generateSql") {
    targetFile.set(baselineSchema)
    encoding.set("UTF8")
    outputAsMultiFiles.set(true)
    outputDirectory.set(layout.projectDirectory.dir("src/main/sql/generated"))
    outputFileExtension.set("sql")
    changeNumberStep.set(10)
    numberOfDigits.set(19)
    excludeTables.add(changeLogTableName)
    schemaOptions {
        setOutputCommit(false)
        isDropIfExists = true
        isCreateIfNotExists = true
        isDecorateSchemaName = false
        isSetSearchPathToSchema = true
    }
}

mapOf("updateDictionaries" to "xlsx", "dictionariesToCsv" to "csv").forEach { (taskName, format) ->
    tasks.register<UpdateDictionariesTask>(taskName) {
        withSchema { _ -> true }
        targetFile.set(baselineSchema)
        directory.set(layout.projectDirectory.dir("src/main/dictionaries"))
        removeOriginalFile.set(false)
        fileType.set(format)
    }
}

// HTML includes local assets and their redistribution licenses; browsing needs no CDN.
tasks.named<GenerateHtmlDocsTask>("generateHtmlDocs") {
    targetFile.set(baselineSchema)
    dictionaryFileDirectory.set(layout.projectDirectory.dir("src/main/dictionaries"))
    dictionaryFileType.set("xlsx")
    outputDirectory.set(layout.projectDirectory.dir("html"))
    multiThread.set(true)
    useSchemaNameDirectory.set(false)
    viewpointsFile.set(layout.projectDirectory.file("src/main/viewpoint/viewpoint.yaml"))
    placeholderPrefix.set("\${")
    placeholderSuffix.set("}")
    placeholders.set(false)
    foreignKeyDefinitionDirectory.set(layout.projectDirectory.dir("src/main/foreignkey"))
}

tasks.register<GenerateDataConfigTask>("generateDataConfig") {
    debug.set(false)
    dataSource { properties.from(dataSourceFile) }
    outputDirectory.set(layout.projectDirectory.dir("src/main/generator"))
    foreignKeyDefinitionDirectory.set(layout.projectDirectory.dir("src/main/foreignkey"))
    sqlType.set("INSERT")
    fileType.set("EXCEL")
    includeSchemas.addAll(targetSchemas)
    excludeTables.add(changeLogTableName)
    onlyCurrentSchema.set(true)
}

tasks.register<GenerateDataTask>("generateData") {
    debug.set(false)
    runtimeClasspath.setFrom(sourceSets.main.get().runtimeClasspath)
    directory.set(layout.projectDirectory.dir("src/main/generator"))
    includes.set(listOf("**/*.$generatorFormat"))
    doFirst {
        if (inputFiles.isEmpty) {
            throw GradleException(
                "No $generatorFormat generator configurations found in ${directory.get().asFile}"
            )
        }
    }
    foreignKeyDefinitionDirectory.set(layout.projectDirectory.dir("src/main/foreignkey"))
    dataSource { properties.from(dataSourceFile) }
    evaluator { addPackageImport("functions") }
    // Commit after each JDBC batch (dmlBatchSize defaults to 500 rows).
    batchesPerCommit.set(1L)
    onlyCurrentSchema.set(true)
}

mapOf("generatorToYaml" to ("YAML" to "yaml"), "generatorToExcel" to ("EXCEL" to "xlsx")).forEach {
    (taskName, format) ->
    tasks.register<ConvertGeneratorConfigTask>(taskName) {
        debug.set(false)
        directory.set(layout.projectDirectory.dir("src/main/generator"))
        includes.add("**/*.*")
        excludes.add("**/*.${format.second}")
        fileType.set(format.first)
        recursive.set(true)
        removeOriginalFile.set(false)
    }
}

// These diagnostic tasks require a MySQL connection.
mapOf(
        "showConnections" to "SHOW PROCESSLIST",
        "showErrors" to "SHOW ERRORS",
        "showWarnings" to "SHOW WARNINGS",
    )
    .forEach { (taskName, query) ->
        tasks.register<SqlQueryTask>(taskName) {
            debug.set(false)
            dataSource { properties.from(dataSourceFile) }
            sql.set(query)
            outputFormatType.set("TABLE")
        }
    }

tasks.register<AvailableFontsTask>("availableFonts")

// Keep the engine's safe Transform operation; no database is contacted while configuring.
// PostgreSQL resolves AUTO to TRUNCATE; YugabyteDB and CockroachDB resolve it to DELETE.
// replacement is not in the published 0.92.0 plugin. With a release without it the property
// does not exist and this block configures nothing.
tasks
    .matching { it.name == "executeMigrationModels" || it.name == "runMigrationPipeline" }
    .configureEach {
        if (hasProperty("replacement")) {
            @Suppress("UNCHECKED_CAST") (property("replacement") as Property<String>).set("AUTO")
        }
    }

// Transform with a Java tree step on PostgreSQL. stepClasspath takes the classes compiled
// from src/transform/java, so editing BuildOrders.java and running the task recompiles it.
// Tree steps from YAML need sqlapp 0.94.0 or later; with an older plugin the task has no
// stepClasspath and this block configures nothing.
val transformDataSourceFile =
    layout.projectDirectory.file(
        providers
            .gradleProperty("transformDataSourceProperties")
            .getOrElse("./src/main/config/local/transform-dataSource.properties")
    )

tasks
    .matching { it.name == "executeMigrationModels" }
    .configureEach {
        if (hasProperty("stepClasspath")) {
            val task = this as ExecuteMigrationModelsTask
            task.configurationFile.set(layout.projectDirectory.file("src/transform/models.yaml"))
            task.dataSource { properties.from(transformDataSourceFile) }
            task.runtimeClasspath.setFrom(
                configurations.named(transform.runtimeClasspathConfigurationName)
            )
            (property("stepClasspath") as ConfigurableFileCollection).from(transform.output)
        }
    }
