/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.command.migration.transfer;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Offline contract tests: no JDBC driver, connection or database is needed. */
class TransferJobConfigurationIOTest {
	@Test
	void tableReplacementRequiresVerifiedDirectCopyIntoExistingTables() {
		String job = "formatVersion: 1\nsource: source\ntarget: target\ntables: [ITEMS]\nschemaMode: REQUIRE_EXISTING\ntargetPreparation: TABLE_REPLACE\n";
		var configuration = io.validate(job);
		assertEquals(TransferJobConfiguration.TargetPreparation.TABLE_REPLACE,
				configuration.effectiveTargetPreparation());
		assertEquals(configuration, io.validate(io.format(configuration)));
		assertThrows(IllegalArgumentException.class, () -> io.validate(job + "verify: false\n"));
		assertThrows(IllegalArgumentException.class,
				() -> io.validate(job.replace("REQUIRE_EXISTING", "CREATE_MISSING")));
		assertThrows(IllegalArgumentException.class,
				() -> io.validate(job + "dataMode: FILE\nfiles: {directory: packages, nullValue: __NULL__}\n"));
	}

	@Test
	void tsvUsesAnExplicitNullTokenAndRejectsItsDelimiterWithoutChangingCsvDefaults() {
		var settings = new TransferJobConfiguration.FileTransfer("packages", TransferJobConfiguration.FileFormat.TSV,
				"UTF-8", "null,value");
		assertEquals("null,value", settings.nullValue());
		var configuration = io
				.validate(yaml + "dataMode: FILE\nfiles: {directory: packages, format: TSV, nullValue: '__NULL__'}\n");
		assertEquals(TransferJobConfiguration.FileFormat.TSV, configuration.files().format());
		assertEquals(configuration, io.validate(io.format(configuration)));
		for (String invalid : new String[] { "", "a\tb", "a\"b", "a\nb" })
			assertThrows(IllegalArgumentException.class, () -> new TransferJobConfiguration.FileTransfer("packages",
					TransferJobConfiguration.FileFormat.TSV, "UTF-8", invalid));
		assertEquals(TransferJobConfiguration.FileFormat.CSV,
				new TransferJobConfiguration.FileTransfer("packages", null, null, "__NULL__").format());
	}

	@Test
	void temporalExportDefaultsToWarningsAndAllowsExplicitErrorPolicy() {
		final var io = new TransferJobConfigurationIO();
		final String yaml = "formatVersion: 1\nsource: source\ntarget: target\ntables: [ITEMS]\nschemaMode: REQUIRE_EXISTING\ndataMode: FILE\nfiles: {directory: packages, nullValue: __NULL__}";
		assertEquals(TransferJobConfiguration.TemporalPolicy.WARN,
				io.validate(yaml).files().unsupportedTemporalPolicy());
		final var strict = io
				.validate(yaml.replace("nullValue: __NULL__", "nullValue: __NULL__, unsupportedTemporalPolicy: ERROR"));
		assertEquals(TransferJobConfiguration.TemporalPolicy.ERROR, strict.files().unsupportedTemporalPolicy());
		assertEquals(strict, io.validate(io.format(strict)));
		assertThrows(IllegalArgumentException.class, () -> io.validate(
				yaml.replace("nullValue: __NULL__", "nullValue: __NULL__, unsupportedTemporalPolicy: IGNORE")));
	}

	@Test
	void incrementalSettingsRoundTripAndAreValidated() {
		final String job = yaml
				+ "targetPreparation: INCREMENTAL\nincremental:\n  PUBLIC.ITEMS: {cursor: UPDATED_AT, lookback: PT10M}\n";
		final var parsed = io.validate(job);
		assertEquals(new TransferJobConfiguration.Incremental("UPDATED_AT", "PT10M"),
				parsed.incrementalFor("PUBLIC.ITEMS"));
		assertEquals(parsed, io.validate(io.format(parsed)));
		assertEquals(parsed.incremental(), parsed.withDefaultConversion(null).incremental());
		// Without entries every table is a whole-table window.
		assertNull(io.validate(yaml + "targetPreparation: INCREMENTAL\n").incrementalFor("PUBLIC.ITEMS"));
		for (String invalid : new String[] { yaml + "incremental:\n  PUBLIC.ITEMS: {cursor: UPDATED_AT}\n",
				yaml + "targetPreparation: INCREMENTAL\nincremental:\n  PUBLIC.OTHER: {cursor: UPDATED_AT}\n",
				yaml + "targetPreparation: INCREMENTAL\nincremental:\n  PUBLIC.ITEMS: {cursor: UPDATED_AT, lookback: -PT1M}\n",
				yaml + "targetPreparation: INCREMENTAL\nincremental:\n  PUBLIC.ITEMS: {cursor: UPDATED_AT, lookback: ten}\n",
				yaml + "targetPreparation: INCREMENTAL\nincremental:\n  PUBLIC.ITEMS: {lookback: PT1M}\n",
				yaml + "targetPreparation: INCREMENTAL\nverify: false\n",
				yaml + "targetPreparation: INCREMENTAL\ninsertMethod: JDBC_BATCH\n" })
			assertThrows(IllegalArgumentException.class, () -> io.validate(invalid), invalid);
	}

	@Test
	void incrementalBoundsSubtractTheLookbackInTheCursorType() {
		assertEquals("2026-03-01T09:50:00",
				TransferIncrementalWindow.lowerBound(java.sql.Timestamp.valueOf("2026-03-01 10:00:00"), "PT10M", "T"));
		assertEquals("2026-03-01T10:00:00.123456", TransferIncrementalWindow
				.lowerBound(java.time.LocalDateTime.of(2026, 3, 1, 10, 0, 0, 123_456_000), null, "T"));
		assertEquals("2026-02-27",
				TransferIncrementalWindow.lowerBound(java.time.LocalDate.of(2026, 3, 1), "PT25H", "T"));
		assertEquals("2026-03-01T09:00:00+09:00", TransferIncrementalWindow
				.lowerBound(java.time.OffsetDateTime.parse("2026-03-01T10:00:00+09:00"), "PT1H", "T"));
		assertEquals("90", TransferIncrementalWindow.lowerBound(100L, "10", "T"));
		assertEquals("99.5", TransferIncrementalWindow.lowerBound(new java.math.BigDecimal("100.0"), "0.5", "T"));
		assertThrows(IllegalArgumentException.class, () -> TransferIncrementalWindow.lowerBound(100, "PT1M", "T"));
		assertThrows(IllegalArgumentException.class,
				() -> TransferIncrementalWindow.lowerBound(java.time.LocalDate.now(), "1", "T"));
		assertThrows(IllegalArgumentException.class, () -> TransferIncrementalWindow.lowerBound("text", null, "T"));
	}

	@Test
	void incrementalDefaultsRecognizeCommonColumnNames() {
		for (String name : new String[] { "UPDATED_AT", "UPD_DT", "LAST_MODIFIED", "LASTUPDATE_DT", "update_date",
				"MODIFIED_ON", "KOSHIN_NICHIJI", "UPDATE_DATETIME" })
			assertTrue(TransferIncrementalDefaults.matches(name,
					java.util.Set.of("upd", "update", "updated", "modified", "lastupdate", "lastmodified", "koshin")),
					name);
		for (String name : new String[] { "PRODUCT_CODE", "MODEL_NO", "SHIPPED_AT" })
			assertFalse(TransferIncrementalDefaults.matches(name, java.util.Set.of("upd", "update", "mod", "modified")),
					name);
	}

	@Test
	void createForeignKeysDefaultsToTrueAndFalseRequiresADirectJobThatCreatesTables() {
		final var created = io.validate(yaml);
		assertNull(created.createForeignKeys());
		assertTrue(created.effectiveCreateForeignKeys());
		assertFalse(io.format(created).contains("createForeignKeys"));
		final var without = io.validate(yaml + "createForeignKeys: false\n");
		assertFalse(without.effectiveCreateForeignKeys());
		assertEquals(without, io.validate(io.format(without)));
		assertEquals(Boolean.FALSE, without.withDefaultConversion(null).createForeignKeys());
		for (String invalid : new String[] { "schemaMode: REQUIRE_EXISTING",
				"dataMode: FILE\nfiles: {directory: packages, nullValue: __NULL__}",
				"dataMode: SCHEMA_ONLY\nverify: false" })
			assertThrows(IllegalArgumentException.class,
					() -> io.validate(yaml.replace("schemaMode: CREATE_MISSING\n", "")
							+ (invalid.startsWith("schemaMode") ? "" : "schemaMode: CREATE_MISSING\n") + invalid
							+ "\ncreateForeignKeys: false\n"));
	}

	@Test
	void compatibilityPolicyDefaultsToWarningsAndStrictModeIsExplicit() {
		assertEquals(TransferJobConfiguration.CompatibilityPolicy.WARN, io.validate(yaml).compatibilityPolicy());
		final var strict = io.validate(yaml + "compatibilityPolicy: ERROR\n");
		assertEquals(TransferJobConfiguration.CompatibilityPolicy.ERROR, strict.compatibilityPolicy());
		assertEquals(strict, io.validate(io.format(strict)));
		assertThrows(IllegalArgumentException.class, () -> io.validate(yaml + "compatibilityPolicy: IGNORE\n"));
	}

	@TempDir
	Path directory;
	private final TransferJobConfigurationIO io = new TransferJobConfigurationIO();
	private final String yaml = """
			formatVersion: 1
			source: source-db
			target: target-db
			tables: [PUBLIC.ITEMS]
			schemaMode: CREATE_MISSING
			""";

	@Test
	void minimumIntentHasSafeCopyDefaultsAndModelRoundTrips() throws Exception {
		final var configuration = io.validate(yaml);
		assertEquals(10_000, configuration.chunkSize());
		assertTrue(configuration.verify());
		assertEquals(TransferJobConfiguration.SchemaMode.CREATE_MISSING, configuration.schemaMode());
		assertEquals(configuration, io.validate(io.format(configuration)));
		assertEquals(configuration, new TransferJobConfiguration("source-db", "target-db", List.of("PUBLIC.ITEMS"),
				TransferJobConfiguration.SchemaMode.CREATE_MISSING));
		assertNull(configuration.mappingFile());
		assertNull(configuration.sourceSchema());
		assertNull(configuration.targetSchema());
		final var copy = new ArrayList<>(List.of("PUBLIC.ITEMS"));
		final var immutable = new TransferJobConfiguration(1, "from", "to", copy,
				TransferJobConfiguration.SchemaMode.REQUIRE_EXISTING, null, null, null, null, null);
		copy.clear();
		assertEquals(List.of("PUBLIC.ITEMS"), immutable.tables());
		assertThrows(UnsupportedOperationException.class, () -> immutable.tables().clear());
	}

	@Test
	void preservesCommentsUnicodeAndExactByteFingerprintAcrossEdits() throws Exception {
		final String text = "# 移行設定\r\n" + yaml.replace("\n", "\r\n") + "sourceSchema: 営業\r\n";
		final Path file = directory.resolve("transfer.yaml");
		final var saved = io.write(file, text, null);
		assertEquals(saved, io.read(file));
		assertArrayEquals(text.getBytes(StandardCharsets.UTF_8), Files.readAllBytes(file));
		final var edited = io.write(file, text + "verify: false\r\n", saved.fingerprint());
		assertNotEquals(saved.fingerprint(), edited.fingerprint());
		assertFalse(edited.configuration().verify());
	}

	@Test
	void relativeMappingFollowsJobAfterMovingItsDirectoryWithoutRequiringMappingToExist() throws Exception {
		final var first = io.write(directory.resolve("original/job.yml"), yaml + "mappingFile: mapping/types.yaml\n",
				null);
		assertEquals(directory.resolve("original/mapping/types.yaml"), first.mappingFile());
		Files.move(directory.resolve("original"), directory.resolve("moved"));
		final var moved = io.read(directory.resolve("moved/job.yml"));
		assertEquals(directory.resolve("moved/mapping/types.yaml"), moved.mappingFile());
		assertEquals(first.fingerprint(), moved.fingerprint());
		assertFalse(Files.exists(moved.mappingFile()));
		assertNull(io.write(directory.resolve("no-mapping.yaml"), yaml, null).mappingFile());
	}

	@Test
	void preservesExplicitTargetAndCopyOptions() {
		final var configuration = io.validate(yaml.replace("CREATE_MISSING", "REQUIRE_EXISTING")
				+ "targetSchema: ARCHIVE\nchunkSize: 250\nverify: false\n");
		assertEquals(TransferJobConfiguration.SchemaMode.REQUIRE_EXISTING, configuration.schemaMode());
		assertEquals("ARCHIVE", configuration.targetSchema());
		assertEquals(250, configuration.chunkSize());
		assertFalse(configuration.verify());
	}

	@Test
	void rejectsIncompleteUnsupportedAndAmbiguousIntentBeforeSaving() {
		for (final String text : List.of("null", "[]", "{}", yaml.replace("formatVersion: 1\n", ""),
				yaml.replace("formatVersion: 1", "formatVersion: 2"), yaml.replace("schemaMode: CREATE_MISSING\n", ""),
				yaml.replace("source: source-db\n", ""), yaml.replace("target: target-db\n", ""),
				yaml.replace("CREATE_MISSING", "DROP_AND_RECREATE"), yaml.replace("[PUBLIC.ITEMS]", "[]"),
				yaml.replace("[PUBLIC.ITEMS]", "[PUBLIC.ITEMS, PUBLIC.ITEMS]"),
				yaml.replace("[PUBLIC.ITEMS]", "[null]"), yaml + "chunkSize: 0\n", yaml + "chunkSize: 1000001\n",
				yaml + "sourceSchema: ''\n", yaml + "mappingFile: ''\n")) {
			assertThrows(IllegalArgumentException.class, () -> io.validate(text), text);
		}
	}

	@Test
	void rejectsUnknownDuplicateMultipleDocumentsAndScalarCoercionWithoutLeakingInput() {
		for (final String text : List.of(yaml + "password: super-secret\n", yaml + "source: other\n",
				yaml + "---\n" + yaml, yaml + "chunkSize: '250'\n", yaml + "verify: 'false'\n",
				yaml + "chunkSize: 1.5\n", yaml.replace("CREATE_MISSING", "0"),
				yaml.replace("source-db", "jdbc:vendor://host/password=super-secret"),
				yaml + "tables: [broken-super-secret\n", yaml + "formatVersion: null\n")) {
			final var failure = assertThrows(IllegalArgumentException.class, () -> io.validate(text));
			assertFalse(failure.getMessage().contains("super-secret"));
			assertNull(failure.getCause());
		}
	}

	@Test
	void rejectsOverwriteAndExternalChangesWithoutChangingExistingBytes() throws Exception {
		final Path file = directory.resolve("transfer.yaml");
		final var saved = io.write(file, yaml, null);
		assertThrows(IOException.class, () -> io.write(file, yaml, null));
		Files.writeString(file, yaml + "# external change\n");
		assertThrows(IOException.class, () -> io.write(file, yaml, saved.fingerprint()));
		assertEquals(yaml + "# external change\n", Files.readString(file));
		Files.delete(file);
		assertThrows(IOException.class, () -> io.write(file, yaml, saved.fingerprint()));
		assertFalse(Files.exists(file));
	}

	@Test
	void rejectsOversizedOrInvalidUnicodeAndInvalidSaveInputs() throws Exception {
		final Path file = directory.resolve("transfer.yaml");
		Files.write(file, new byte[] { (byte) 0xc3, 0x28 });
		assertThrows(IOException.class, () -> io.read(file));
		Files.writeString(file, "x".repeat(1_048_577));
		assertThrows(Exception.class, () -> io.read(file));
		assertThrows(IllegalArgumentException.class, () -> io.validate("x".repeat(1_048_577)));
		assertThrows(IllegalArgumentException.class, () -> io.validate(yaml + "# \ud800"));
		assertThrows(IllegalArgumentException.class, () -> io.write(directory.resolve("job.xml"), yaml, null));
		assertThrows(IllegalArgumentException.class, () -> io.write(file, yaml, "invalid"));
		final Path invalid = directory.resolve("invalid.yaml");
		assertThrows(IllegalArgumentException.class, () -> io.write(invalid, yaml + "password: secret\n", null));
		assertFalse(Files.exists(invalid));
	}
}
