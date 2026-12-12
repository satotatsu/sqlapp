/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.command.migration.transfer;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import com.sqlapp.data.db.command.migration.bulk.BulkMigrationJobDraftBuilder;
import com.sqlapp.data.schemas.*;
import com.sqlapp.data.db.datatype.DataType;

class TransferJobDraftBuilderTest {
	@TempDir
	Path directory;

	@Test
	void resolvesSavedSelectionsWithoutWritingAndRejectsUnknownDuplicateOrStaleTables() throws Exception {
		var snapshot = schema();
		var builder = new TransferJobDraftBuilder();
		byte[] original = Files.readAllBytes(snapshot.file());
		assertEquals(List.of("PUBLIC.ITEMS"), builder.resolveTables(snapshot, List.of("ITEMS")));
		assertEquals(List.of("PUBLIC.ITEMS"), builder.resolveTables(snapshot, List.of("public.items")));
		assertArrayEquals(original, Files.readAllBytes(snapshot.file()));
		assertThrows(IllegalArgumentException.class, () -> builder.resolveTables(snapshot, List.of()));
		assertThrows(com.sqlapp.exceptions.CommandException.class,
				() -> builder.resolveTables(snapshot, List.of("UNKNOWN")));
		assertThrows(IllegalArgumentException.class,
				() -> builder.resolveTables(snapshot, List.of("ITEMS", "PUBLIC.ITEMS")));
		Files.writeString(snapshot.file(), Files.readString(snapshot.file()) + "\n<!-- changed -->");
		assertThrows(IllegalArgumentException.class, () -> builder.resolveTables(snapshot, List.of("ITEMS")));
	}

	@Test
	void incrementalDraftProposesCursorsAndExplainsThem() throws Exception {
		var model = new Schema("PUBLIC");
		model.getTables().add(table("ORDERS", "UPD_DT", DataType.TIMESTAMP, true, "CREATED_AT"));
		model.getTables().add(table("EVENTS", "NOTE", DataType.VARCHAR, false, "CREATED_AT"));
		model.getTables().add(table("CODES", "NAME", DataType.VARCHAR, false, null));
		var keyless = new Table("TAGS");
		var code = new Column("CODE").setDataType(DataType.VARCHAR).setLength(10).setNotNull(true);
		keyless.getColumns().add(code);
		keyless.setPrimaryKey(code);
		keyless.getColumns().add(new Column("LAST_UPDATED").setDataType(DataType.TIMESTAMP));
		model.getTables().add(keyless);
		Path xml = directory.resolve("incremental.xml");
		model.writeXml(xml.toFile());
		var snapshot = new BulkMigrationJobDraftBuilder().inspect(xml);
		var saved = new TransferJobDraftBuilder().saveIncremental(snapshot,
				List.of("PUBLIC.ORDERS", "PUBLIC.EVENTS", "PUBLIC.CODES", "PUBLIC.TAGS"), 100, null,
				TransferJobConfiguration.SchemaMode.CREATE_MISSING, directory.resolve("load.yaml"));
		var job = new TransferJobConfigurationIO().read(saved.file()).configuration();
		assertEquals(TransferJobConfiguration.TargetPreparation.INCREMENTAL, job.targetPreparation());
		assertFalse(job.effectiveCreateForeignKeys());
		assertEquals(new TransferJobConfiguration.Incremental("UPD_DT", "PT10M"), job.incrementalFor("PUBLIC.ORDERS"));
		assertEquals(new TransferJobConfiguration.Incremental("CREATED_AT", "PT10M"),
				job.incrementalFor("PUBLIC.EVENTS"));
		assertEquals(new TransferJobConfiguration.Incremental("ID", null), job.incrementalFor("PUBLIC.CODES"));
		assertNull(job.incrementalFor("PUBLIC.TAGS"));
		var text = Files.readString(saved.file());
		assertTrue(
				text.contains("# PUBLIC.EVENTS: cursor CREATED_AT: creation time; updated rows are not copied again"),
				text);
		assertTrue(text.contains("# PUBLIC.TAGS: no cursor candidate; the whole table is copied on every run;"
				+ " LAST_UPDATED looks like an update time but allows NULL"), text);
	}

	private static Table table(String name, String column, DataType type, boolean notNull, String created) {
		var table = new Table(name);
		var id = new Column("ID").setDataType(DataType.INT).setNotNull(true);
		table.getColumns().add(id);
		table.setPrimaryKey(id);
		table.getColumns().add(new Column(column).setDataType(type).setNotNull(notNull));
		if (created != null)
			table.getColumns().add(new Column(created).setDataType(DataType.TIMESTAMP).setNotNull(true));
		return table;
	}

	@Test
	void authorsCustomGeneratedKeyNamesForBothRoutes() throws Exception {
		var snapshot = schema();
		var builder = new TransferJobDraftBuilder();
		var direct = builder.saveDirect(snapshot, List.of("PUBLIC.ITEMS"), 100, true, null, null,
				TransferJobConfiguration.SchemaMode.CREATE_MISSING_WITH_IDENTITY, directory.resolve("direct-key.yaml"),
				"ROW_ID");
		var schemaOnly = builder.saveSchemaOnly(snapshot, List.of("PUBLIC.ITEMS"), null, null,
				TransferJobConfiguration.SchemaMode.CREATE_MISSING_WITH_IDENTITY, false,
				directory.resolve("schema-key.yaml"), "生成ID");
		assertEquals("ROW_ID",
				new TransferJobConfigurationIO().read(direct.file()).configuration().generatedKeyColumn());
		assertEquals("生成ID",
				new TransferJobConfigurationIO().read(schemaOnly.file()).configuration().generatedKeyColumn());
	}

	@Test
	void directDraftAcceptsKeylessInsertWhileGenericDraftRetainsKeyRequirements() throws Exception {
		var model = new Schema("");
		model.setCatalogName("CATALOG");
		var table = new Table("NO_KEY");
		table.getColumns().add(new Column("VALUE").setDataType(DataType.INT));
		model.getTables().add(table);
		Path xml = directory.resolve("keyless.xml");
		model.writeXml(xml.toFile());
		var generic = new BulkMigrationJobDraftBuilder();
		var snapshot = generic.inspect(xml);
		assertEquals(List.of("NO_KEY"), new TransferJobDraftBuilder().resolveTables(snapshot, List.of("NO_KEY")));
		assertThrows(IllegalArgumentException.class, () -> generic.draft(snapshot, List.of("NO_KEY"), "", 100, true));
		var saved = new TransferJobDraftBuilder().saveDirect(snapshot, List.of("NO_KEY"), 100, true, null, "PUBLIC",
				TransferJobConfiguration.SchemaMode.CREATE_MISSING_WITH_IDENTITY, directory.resolve("keyless.yaml"));
		assertEquals(List.of("NO_KEY"), saved.configuration().tables());
		assertEquals(TransferJobConfiguration.SchemaMode.CREATE_MISSING_WITH_IDENTITY,
				saved.configuration().schemaMode());
	}

	@Test
	void authorsSharedDirectIntentWithOptionalPolicyAndTargetSchemaAndNeverOverwrites() throws Exception {
		final var snapshot = schema();
		final var builder = new TransferJobDraftBuilder();
		final var saved = builder.saveDirect(snapshot, List.of("PUBLIC.ITEMS"), 250, true,
				TransferJobConfiguration.CompatibilityPolicy.ERROR, "ARCHIVE", directory.resolve("transfer.yaml"));
		assertEquals(saved, new TransferJobConfigurationIO().read(saved.file()));
		assertEquals(TransferJobConfiguration.DataMode.JDBC_DIRECT, saved.configuration().dataMode());
		assertNull(saved.configuration().files());
		assertEquals("PUBLIC", saved.configuration().sourceSchema());
		assertEquals("ARCHIVE", saved.configuration().targetSchema());
		assertEquals(TransferJobConfiguration.CompatibilityPolicy.ERROR, saved.configuration().compatibilityPolicy());
		assertFalse(saved.text().contains("schemaFile"));
		assertFalse(saved.text().contains("jdbc:"));
		assertThrows(Exception.class,
				() -> builder.saveDirect(snapshot, List.of("PUBLIC.ITEMS"), 250, true, null, null, saved.file()));
		assertEquals(saved, new TransferJobConfigurationIO().read(saved.file()));
	}

	@Test
	void changedSchemaOrInvalidSelectionCannotPublishAJob() throws Exception {
		final var snapshot = schema();
		final var file = directory.resolve("transfer.yaml");
		final var builder = new TransferJobDraftBuilder();
		assertThrows(Exception.class,
				() -> builder.saveDirect(snapshot, List.of("MISSING"), 100, true, null, null, file));
		assertFalse(Files.exists(file));
		Files.writeString(snapshot.file(), Files.readString(snapshot.file()) + "\n<!-- modified -->");
		assertThrows(Exception.class,
				() -> builder.saveDirect(snapshot, List.of("ITEMS"), 100, true, null, null, file));
		assertFalse(Files.exists(file));
	}

	@Test
	void missingTablePreparationIsSavedOnlyWhenExplicitlySelected() throws Exception {
		final var saved = new TransferJobDraftBuilder().saveDirect(schema(), List.of("PUBLIC.ITEMS"), 100, true, null,
				null, TransferJobConfiguration.SchemaMode.CREATE_MISSING, directory.resolve("transfer.yaml"));
		assertEquals(TransferJobConfiguration.SchemaMode.CREATE_MISSING,
				new TransferJobConfigurationIO().read(saved.file()).configuration().schemaMode());
	}

	private BulkMigrationJobDraftBuilder.SchemaSnapshot schema() throws Exception {
		return schema("PUBLIC");
	}

	@Test
	void savedConnectionNamesBecomeTheJobsRuntimeConnectionNames() throws Exception {
		var snapshot = schema();
		var named = new TransferJobDraftBuilder().withConnectionNames("local", "sqlserver");
		var direct = named.saveDirect(snapshot, List.of("PUBLIC.ITEMS"), 100, true, null, null,
				directory.resolve("named-direct.yaml"));
		var schemaOnly = named.saveSchemaOnly(snapshot, List.of("PUBLIC.ITEMS"), null, null,
				directory.resolve("named-schema.yaml"));
		for (var saved : List.of(direct, schemaOnly)) {
			var configuration = new TransferJobConfigurationIO().read(saved.file()).configuration();
			assertEquals("local", configuration.source());
			assertEquals("sqlserver", configuration.target());
		}
		var defaults = new TransferJobDraftBuilder().saveDirect(snapshot, List.of("PUBLIC.ITEMS"), 100, true, null,
				null, directory.resolve("default-direct.yaml"));
		assertEquals("source", defaults.configuration().source());
		assertEquals("target", defaults.configuration().target());
		assertThrows(IllegalArgumentException.class,
				() -> new TransferJobDraftBuilder().withConnectionNames("jdbc:x", "target"));
		assertThrows(IllegalArgumentException.class,
				() -> new TransferFileJobDraftBuilder().withConnectionNames("1st", "target"));
	}

	@Test
	void unnamedAccessSchemaIsOmittedForDirectAndSchemaOnlyJobs() throws Exception {
		var snapshot = schema("");
		var builder = new TransferJobDraftBuilder();
		var direct = builder.saveDirect(snapshot, List.of("ITEMS"), 100, true, null, "PUBLIC",
				directory.resolve("direct.yaml"));
		var schemaOnly = builder.saveSchemaOnly(snapshot, List.of("ITEMS"), null, "PUBLIC",
				directory.resolve("schema.yaml"));
		assertNull(direct.configuration().sourceSchema());
		assertNull(schemaOnly.configuration().sourceSchema());
		assertFalse(direct.text().contains("sourceSchema:"));
		assertFalse(schemaOnly.text().contains("sourceSchema:"));
	}

	private BulkMigrationJobDraftBuilder.SchemaSnapshot schema(String name) throws Exception {
		final var schema = new Schema(name);
		final var table = new Table("ITEMS");
		final var id = new Column("ID").setDataType(DataType.INT).setNotNull(true);
		table.getColumns().add(id);
		table.setPrimaryKey(id);
		schema.getTables().add(table);
		final var file = directory.resolve("source-schema.xml");
		schema.writeXml(file.toFile());
		return new BulkMigrationJobDraftBuilder().inspect(file);
	}
}
