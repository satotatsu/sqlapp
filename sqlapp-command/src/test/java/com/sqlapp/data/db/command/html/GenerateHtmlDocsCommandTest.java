/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-command.
 *
 * sqlapp-command is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-command is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-command.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package com.sqlapp.data.db.command.html;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.sqlapp.data.db.command.viewpoint.SchemaViewpointsIO;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.data.schemas.Catalog;
import com.sqlapp.data.schemas.CharacterSemantics;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.NotNullConstraint;
import com.sqlapp.data.schemas.Index;
import com.sqlapp.data.schemas.IndexType;
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.SchemaUtils;
import com.sqlapp.data.schemas.SystemVersioning;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.data.schemas.TemporalPeriod;
import com.sqlapp.data.schemas.TemporalPeriodType;
import com.sqlapp.data.schemas.VectorDistanceType;
import com.sqlapp.data.schemas.viewpoint.SchemaViewpoint;
import com.sqlapp.data.schemas.viewpoint.SchemaViewpoints;
import com.sqlapp.util.YamlConverter;

public class GenerateHtmlDocsCommandTest {
	@TempDir
	protected File testProjectDir;
	// protected File testProjectDir = new File("./");

	@Test
	void generatesOfflineAssetsAndRedistributionNoticesForBothHighlighters() throws Exception {
		for (HighlightMethod method : HighlightMethod.values()) {
			Catalog catalog = new Catalog("DB");
			Schema schema = new Schema("PUBLIC");
			Table table = new Table("ORDERS");
			table.getColumns().add(new Column("ID").setDataType(DataType.BIGINT));
			schema.getTables().add(table);
			catalog.getSchemas().add(schema);
			Path output = testProjectDir.toPath().resolve(method.name());
			GenerateHtmlDocsCommand command = new GenerateHtmlDocsCommand();
			command.setCatalog(catalog);
			command.setOutputDirectory(output.toFile());
			command.setMultiThread(false);
			command.getRenderOptions().setHighlightMethod(method);
			command.run();
			assertTrue(Files.isRegularFile(output.resolve("assets/NOTICE.txt")));
			assertTrue(Files.isRegularFile(output.resolve("assets/SOURCES.sha256")));
			for (String line : Files.readAllLines(output.resolve("assets/SOURCES.sha256"))) {
				if (line.isBlank() || line.startsWith("#")) {
					continue;
				}
				String[] parts = line.split("  ", 2);
				byte[] bytes = Files.readAllBytes(output.resolve("assets").resolve(parts[1]));
				String digest = java.util.HexFormat.of()
						.formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
				assertEquals(parts[0], digest, parts[1]);
			}
			for (HighlightMethod licensed : HighlightMethod.values()) {
				String path = licensed.getCommonPath() + licensed.getVersion() + "/LICENSE";
				try (var bundled = getClass().getResourceAsStream(path)) {
					assertTrue(
							java.util.Arrays.equals(bundled.readAllBytes(), Files.readAllBytes(output.resolve(path))),
							path);
				}
			}
			var references = java.util.regex.Pattern.compile("<(?:script|link)\\b[^>]*(?:src|href)=\"([^\"]+)\"");
			try (var pages = Files.walk(output)) {
				for (Path page : pages.filter(path -> path.toString().endsWith(".html")).toList()) {
					String html = Files.readString(page);
					assertFalse(html.contains("jquery"), page.toString());
					assertTrue(html.contains("assets/NOTICE.txt"), page.toString());
					var matcher = references.matcher(html);
					int count = 0;
					while (matcher.find()) {
						String path = matcher.group(1);
						assertFalse(path.startsWith("//") || path.contains(":"), path);
						assertTrue(Files.isRegularFile(page.getParent().resolve(path)), page + " -> " + path);
						count++;
					}
					assertEquals(method.getJs().length + method.getCss().length, count, page.toString());
				}
			}
		}
	}

	@Test
	void encodesMermaidDownloadFileNames() {
		RelationImageHolder holder = new RelationImageHolder(new File("diagram.svg"), "", "");
		holder.setMermaidFile(new File("図 & 100%+#.mmd"));
		assertEquals("%E5%9B%B3%20%26%20100%25%2B%23.mmd", holder.getMermaidFileUrl());
	}

	@Test
	void passesTheConfiguredYamlConverterToTheSharedTableReader() {
		final var converter = new YamlConverter();
		final var command = new GenerateHtmlDocsCommand();
		command.setYamlConverter(converter);

		assertSame(converter, command.createTableFileReader().getYamlConverter());
	}

	@Test
	public void testRun() throws IOException {
		File outputDir = new File(testProjectDir, "html");
		File dicDir = new File(testProjectDir, "dictionaries");
		Catalog catalog = SchemaUtils.readXml(new File("src/test/resources/schemas/catalog.xml"));
		GenerateHtmlDocsCommand command = new GenerateHtmlDocsCommand();
		Schema schema = catalog.getSchemas().get("PUBLIC");
		schema.getTables().forEach(t -> {
			t.getColumns().forEach(c -> {
				c.getSpecifics().put("DUMMY_SPEC", 10);
			});
			t.getColumns().forEach(c -> {
				c.getStatistics().put("DUMMY_STAT1", 10);
				c.getStatistics().put("DUMMY_STAT2", 20);
			});
		});
		command.setCatalog(catalog);
		command.setOutputDirectory(outputDir);
		command.setDictionaryFileDirectory(dicDir);
		command.setPlaceholders(true);
		command.setMultiThread(true);
		command.run();
		assertMermaidDownloads(outputDir.toPath());
		assertTableDetailsHaveDdlAndRelations(outputDir.toPath());
		String local = Files.readString(outputDir.toPath().resolve(
				"diagrams/" + HtmlUtils.objectFullPath(schema.getTables().get("ACCOUNTS_RECEIVABLE")) + ".mmd"));
		assertTrue(local.contains("ACCOUNTS_RECEIVABLE"));
		assertTrue(local.contains("CUSTOMERS"));
		assertFalse(local.contains("PRODUCTS"));
		String svg = Files.readString(outputDir.toPath().resolve(
				"diagrams/" + HtmlUtils.objectFullPath(schema.getTables().get("ACCOUNTS_RECEIVABLE")) + ".svg"));
		assertTrue(
				svg.contains("../tables/" + HtmlUtils.objectFullPath(schema.getTables().get("CUSTOMERS")) + ".html"));
	}

	@Test
	public void testViewpointGroupFiltersDocumentationSchemaModel() throws IOException {
		File outputDir = new File(testProjectDir, "viewpoint-html");
		Catalog catalog = SchemaUtils.readXml(new File("src/test/resources/schemas/catalog.xml"));
		SchemaViewpoints viewpoints = new SchemaViewpoints();
		SchemaViewpoint viewpoint = new SchemaViewpoint();
		viewpoint.setId("sales");
		viewpoint.getTables().add("PUBLIC.CUSTOMERS");
		viewpoint.getTables().add("PUBLIC.INVOICES");
		viewpoints.getViewpoints().add(viewpoint);
		File viewpointsFile = new File(testProjectDir, "viewpoints.yaml");
		new SchemaViewpointsIO().write(viewpointsFile, viewpoints);

		GenerateHtmlDocsCommand command = new GenerateHtmlDocsCommand();
		command.setCatalog(catalog);
		command.setOutputDirectory(outputDir);
		command.setMultiThread(false);
		command.setViewpointsFile(viewpointsFile);
		command.setViewpointId("sales");
		command.run();

		assertEquals(2, command.getResolvedViewpointTableIds().size());
		assertTrue(catalog.getSchemas().stream().flatMap(schema -> schema.getTables().stream())
				.anyMatch(table -> "CUSTOMERS".equals(table.getName())));
		Path invoicePath;
		try (var paths = Files.list(new File(outputDir, "tables").toPath())) {
			invoicePath = paths.filter(path -> path.getFileName().toString().contains("INVOICES")).findFirst()
					.orElseThrow();
		}
		String tableHtml = java.nio.file.Files.readString(invoicePath);
		assertTrue(tableHtml.contains("href=\"#DDL\""));
		assertTrue(tableHtml.contains("CREATE"));
		assertTrue(tableHtml.contains("id=\"Relationships\""));
		assertFalse(tableHtml.contains("id=\"Viewpoints\""));
		assertFalse(tableHtml.contains("viewpoint-sales.svg"));
		String relationshipsHtml = java.nio.file.Files.readString(new File(outputDir, "relationships.html").toPath());
		assertTrue(relationshipsHtml.contains("AllRelationships"));
		assertTrue(relationshipsHtml.contains("Viewpoint_sales"));
		assertTrue(relationshipsHtml.contains("viewpoint-sales.svg"));
		assertTrue(relationshipsHtml.contains("viewpoint-sales.mmd"));
		assertFalse(tableHtml.contains("viewpoint-sales.mmd"));
		assertMermaidDownloads(outputDir.toPath());
		try (var paths = java.nio.file.Files.list(new File(outputDir, "tables").toPath())) {
			assertTrue(paths.anyMatch(path -> path.getFileName().toString().contains("CUSTOMERS")));
		}
	}

	@Test
	void downloadsInheritanceAndPartitionRelationsFromXml() throws Exception {
		Catalog catalog = new Catalog("CAT");
		Schema schema = new Schema("PUBLIC");
		catalog.getSchemas().add(schema);
		Table parent = new Table("BASE");
		Table inheritanceOnlyParent = new Table("OTHER_BASE");
		Table child = new Table("DERIVED");
		Table partition = new Table("PARTITION");
		for (Table table : java.util.List.of(parent, inheritanceOnlyParent, child, partition)) {
			schema.getTables().add(table);
			table.getColumns().add(new Column("ID").setDataType(DataType.INT));
			table.setDisplayName("論理_" + table.getName());
		}
		child.getInherits().add(parent);
		child.getInherits().add(inheritanceOnlyParent);
		partition.setPartitionParent(parent, "1", "10");
		parent.getColumns().get("ID").setDefaultValue("'<unsafe>'");
		Path xml = testProjectDir.toPath().resolve("hierarchy.xml");
		try (var stream = Files.newOutputStream(xml)) {
			catalog.writeXml(stream);
		}
		Path dictionaries = Files.createDirectory(testProjectDir.toPath().resolve("hierarchy-dictionaries"));
		var names = new java.util.Properties();
		for (Table table : schema.getTables()) {
			names.setProperty(table.getName() + ".displayName", table.getDisplayName());
		}
		try (var stream = Files.newOutputStream(dictionaries.resolve("tables.xml"))) {
			names.storeToXML(stream, "Logical names", java.nio.charset.StandardCharsets.UTF_8);
		}
		Path output = testProjectDir.toPath().resolve("hierarchy-html");
		GenerateHtmlDocsCommand command = new GenerateHtmlDocsCommand();
		command.setTargetFile(xml.toFile());
		command.setDictionaryFileDirectory(dictionaries.toFile());
		command.setOutputDirectory(output.toFile());
		command.setMultiThread(false);
		command.run();
		assertMermaidDownloads(output);
		for (String suffix : java.util.List.of("", "_logical")) {
			String all = Files.readString(output.resolve("diagrams/_summary_relations_large" + suffix + ".mmd"));
			assertTrue(all.contains(": \"inherits\""));
			assertTrue(all.contains(": \"partition of\""));
		}
		assertTableDetailsHaveDdlAndRelations(output);
		String parentHtml = Files.readString(output.resolve("tables/" + HtmlUtils.objectFullPath(parent) + ".html"));
		assertTrue(parentHtml.contains("&lt;unsafe&gt;"));
		assertFalse(parentHtml.contains("<unsafe>"));
		assertTrue(Files.exists(output.resolve("diagrams/" + HtmlUtils.objectFullPath(parent) + ".svg")));
		for (String suffix : java.util.List.of("", "_logical")) {
			String local = Files
					.readString(output.resolve("diagrams/" + HtmlUtils.objectFullPath(parent) + suffix + ".mmd"));
			assertTrue(local.contains(": \"inherits\""));
			assertTrue(local.contains(": \"partition of\""));
			assertFalse(local.contains("OTHER_BASE"));
		}
	}

	@Test
	void createsCompactRelationsWithoutForeignKeys() throws IOException {
		for (boolean logical : new boolean[] { false, true }) {
			Catalog catalog = new Catalog("CAT");
			Schema schema = new Schema("PUBLIC");
			Table table = new Table("WIDE_TABLE");
			catalog.getSchemas().add(schema);
			schema.getTables().add(table);
			for (int i = 0; i < 10; i++) {
				table.getColumns().add(new Column("COL" + i).setDataType(DataType.INT));
			}
			table.setPrimaryKey("PK_WIDE_TABLE", table.getColumns().get("COL9"));
			if (logical) {
				table.setDisplayName("論理テーブル");
			}
			Path output = testProjectDir.toPath().resolve("compact-" + logical);
			GenerateHtmlDocsCommand command = new GenerateHtmlDocsCommand();
			command.setCatalog(catalog);
			command.setOutputDirectory(output.toFile());
			command.setMultiThread(false);
			command.run();

			String html = Files.readString(output.resolve("relationships.html"));
			assertTrue(html.contains("href=\"#Compact\""));
			assertTrue(html.contains("data-diagram-modes"));
			assertTrue(html.contains("data-name-mode=\"physical\" data-detail-mode=\"compact\""));
			assertTrue(html.contains("data-mode-axis=\"name\""));
			assertTrue(html.contains("data-mode-axis=\"detail\""));
			assertTrue(html.contains("document.querySelectorAll('.tabs')"));
			assertFalse(html.contains("//code.jquery.com/"));
			assertFalse(html.contains("function activateTabs("));
			assertEquals(logical, html.contains("href=\"#LogicalCompact\""));
			assertEquals(logical, html.contains("href=\"#LogicalFull\""));
			for (String suffix : logical ? java.util.List.of("", "_logical") : java.util.List.of("")) {
				String name = "_summary_relations_small" + suffix;
				assertTrue(html.contains("diagrams/" + name + ".svg"));
				String svg = Files.readString(output.resolve("diagrams/" + name + ".svg"));
				String mermaid = Files.readString(output.resolve("diagrams/" + name + ".mmd"));
				for (String diagram : java.util.List.of(svg, mermaid)) {
					assertTrue(diagram.contains("COL0"));
					assertTrue(diagram.contains("COL9"));
					assertFalse(diagram.contains("COL7"));
				}
				String full = Files.readString(output.resolve("diagrams/_summary_relations_large" + suffix + ".mmd"));
				assertTrue(full.contains("COL7"));
			}
		}
	}

	@Test
	void preservesOracleVarcharLengthsAndCharacterSemanticsInDdl() {
		Catalog catalog = new Catalog("CAT");
		catalog.setProductName("Oracle").setProductMajorVersion(19).setProductMinorVersion(0);
		Schema schema = new Schema("APP");
		Table table = new Table("SAMPLE");
		catalog.getSchemas().add(schema);
		schema.getTables().add(table);
		table.getColumns().add(new Column("TEXT").setDataType(DataType.VARCHAR).setLength(2048));
		table.getColumns().add(new Column("BYTE_TEXT").setDataType(DataType.VARCHAR).setLength(4000)
				.setCharacterSemantics(CharacterSemantics.Byte));
		table.getColumns().add(new Column("CHAR_TEXT").setDataType(DataType.VARCHAR).setLength(2048)
				.setCharacterSemantics(CharacterSemantics.Char));

		String ddl = new GenerateHtmlDocsCommand().createTableDdl(table);

		assertTrue(ddl.contains("VARCHAR2(2048)"), ddl);
		assertTrue(ddl.contains("VARCHAR2(4000 BYTE)"), ddl);
		assertTrue(ddl.contains("VARCHAR2(2048 CHAR)"), ddl);
		assertFalse(ddl.contains("CLOB"), ddl);
	}

	@Test
	void retainsOracleMaxStringSizeForTableDdl() throws Exception {
		for (String mode : new String[] { "STANDARD", "EXTENDED" }) {
			Catalog catalog = new Catalog("CAT");
			catalog.setProductName("Oracle").setProductMajorVersion(19).setProductMinorVersion(0);
			var dialect = DialectResolver.getInstance().getDialect("Oracle", 19, 0, null,
					java.util.Map.of("oracle.maxStringSize", mode));
			catalog.setDialect(dialect);
			Schema schema = new Schema("APP");
			Table table = new Table("SAMPLE");
			catalog.getSchemas().add(schema);
			schema.getTables().add(table);
			table.getColumns().add(new Column("TEXT").setDataType(DataType.VARCHAR).setLength(5000));

			String ddl = new GenerateHtmlDocsCommand().createTableDdl(table);

			assertSame(dialect, table.getDialect());
			assertEquals("EXTENDED".equals(mode), ddl.contains("VARCHAR2(5000)"), ddl);
			assertEquals("STANDARD".equals(mode), ddl.contains("CLOB"), ddl);
			Schema restoredSchema = SchemaUtils.readXml(new java.io.StringReader(schema.clone().asXml()));
			assertEquals(ddl, new GenerateHtmlDocsCommand().createTableDdl(restoredSchema.getTables().get("SAMPLE")));
			Catalog restored = SchemaUtils.readXml(new java.io.StringReader(catalog.asXml()));
			Table restoredTable = restored.getSchemas().get("APP").getTables().get("SAMPLE");
			assertEquals(ddl, new GenerateHtmlDocsCommand().createTableDdl(restoredTable));
		}
	}

	@Test
	void usesExplicitDialectForDetachedTableDdl() {
		Table table = new Table("SAMPLE");
		table.setDialect(DialectResolver.getInstance().getDialect("Oracle", 19, 0));
		table.getColumns().add(new Column("TEXT").setDataType(DataType.VARCHAR).setLength(2048));

		String ddl = new GenerateHtmlDocsCommand().createTableDdl(table);

		assertTrue(ddl.contains("VARCHAR2(2048)"), ddl);
		assertFalse(ddl.contains("CLOB"), ddl);
	}

	@Test
	void separatesOracleTableAndIndexDdlWithoutNullTerminators() {
		Catalog catalog = new Catalog("CAT");
		catalog.setProductName("Oracle").setProductMajorVersion(19).setProductMinorVersion(0);
		Schema schema = new Schema("APP");
		Table table = new Table("SAMPLE");
		catalog.getSchemas().add(schema);
		schema.getTables().add(table);
		Column column = new Column("ID").setDataType(DataType.INT);
		table.getColumns().add(column);
		table.getIndexes().add(new Index("IX_SAMPLE", column));

		String ddl = new GenerateHtmlDocsCommand().createTableDdl(table);

		assertTrue(ddl.contains("CREATE TABLE"));
		assertTrue(ddl.contains("CREATE INDEX"));
		assertFalse(ddl.contains("null"));
		assertTrue(ddl.contains("\n;\nCREATE INDEX"), ddl);
		assertTrue(ddl.endsWith(";"), ddl);
	}

	@Test
	void createsDdlWithoutDatabaseProductMetadata() {
		Catalog catalog = new Catalog("CAT");
		Schema schema = new Schema("PUBLIC");
		Table table = new Table("SAMPLE");
		catalog.getSchemas().add(schema);
		schema.getTables().add(table);
		table.getColumns().add(new Column("ID").setDataType(DataType.INT).setNotNull(true));
		table.getColumns().add(new Column("VALUE").setDataType(DataType.VARCHAR).setLength(30));
		table.setPrimaryKey("PK_SAMPLE", table.getColumns().get("ID"));

		String ddl = new GenerateHtmlDocsCommand().createTableDdl(table);

		assertTrue(ddl.contains("CREATE TABLE"));
		assertTrue(ddl.contains("SAMPLE"));
		assertTrue(ddl.contains("PRIMARY KEY"));
	}

	private void assertTableDetailsHaveDdlAndRelations(Path output) throws IOException {
		try (var paths = Files.list(output.resolve("tables"))) {
			for (Path html : paths.filter(path -> path.toString().endsWith(".html")).toList()) {
				String content = Files.readString(html);
				assertTrue(content.contains("href=\"#DDL\""), html.toString());
				assertTrue(content.contains("<div id=\"DDL\">"), html.toString());
				assertTrue(content.contains("CREATE"), html.toString());
				assertTrue(content.contains("href=\"#Relationships\""), html.toString());
				assertTrue(content.contains("id=\"Relationships\""), html.toString());
				String diagramName = html.getFileName().toString().replace(".html", "");
				assertTrue(content.contains("src=\"../diagrams/" + diagramName + ".svg\""), html.toString());
				assertTrue(Files.exists(output.resolve("diagrams/" + diagramName + ".svg")));
				assertTrue(Files.exists(output.resolve("diagrams/" + diagramName + ".mmd")));
				assertFalse(content.contains("id=\"Viewpoints\""), html.toString());
			}
		}
	}

	private void assertMermaidDownloads(Path output) throws IOException {
		// Verify the common viewer on overview, viewpoint, schema and table pages.
		var frames = java.util.regex.Pattern.compile("<iframe[^>]*class=\"diagram-frame\"[^>]*>");
		try (var paths = Files.walk(output)) {
			for (Path html : paths.filter(path -> path.toString().endsWith(".html")).toList()) {
				String content = Files.readString(html);
				var matcher = frames.matcher(content);
				if (!matcher.find()) {
					continue;
				}
				assertTrue(content.contains("id=\"diagram-controls\""), html.toString());
				assertTrue(content.contains("data-diagram-action=\"fit\""), html.toString());
				assertTrue(content.contains("<template class=\"diagram-source\">&lt;svg"), html.toString());
				assertTrue(content.contains("class=\"diagram-search\" hidden"), html.toString());
				assertTrue(content.contains("class=\"diagram-legend\""), html.toString());
				assertTrue(content.contains("<dt>NN</dt>"), html.toString());
				assertTrue(content.contains("aria-controls"), html.toString());
				assertTrue(content.contains("data-table-key="), html.toString());
				assertTrue(content.contains("class=\"diagram-open\" target=\"_blank\" rel=\"noopener\""));
				assertTrue(content.contains("class=\"diagram-download\" download"));
				do {
					assertTrue(matcher.group().matches(".*title=\"[^\"]+\".*"), html.toString());
				} while (matcher.find());
			}
		}
		try (var paths = Files.walk(output.resolve("diagrams"))) {
			for (Path svg : paths.filter(path -> path.toString().endsWith(".svg")).toList()) {
				Path mmd = svg.resolveSibling(svg.getFileName().toString().replaceFirst("\\.svg$", ".mmd"));
				assertTrue(Files.readString(mmd).startsWith("erDiagram\n"), mmd.toString());
			}
		}
		int links = 0;
		var pattern = java.util.regex.Pattern.compile("href=\"([^\"]+\\.mmd)\" download");
		try (var paths = Files.walk(output)) {
			for (Path html : paths.filter(path -> path.toString().endsWith(".html")).toList()) {
				var matcher = pattern.matcher(Files.readString(html));
				while (matcher.find()) {
					String target = java.net.URLDecoder.decode(matcher.group(1),
							java.nio.charset.StandardCharsets.UTF_8);
					assertTrue(Files.isRegularFile(html.getParent().resolve(target)), target);
					links++;
				}
			}
		}
		assertTrue(links > 0);
	}

	@Test
	public void testTemporalTableDocumentation() throws IOException {
		File outputDir = new File(testProjectDir, "temporal-html");
		Catalog catalog = new Catalog("CATALOG");
		Schema schema = new Schema("PUBLIC");
		Table table = new Table("AUDIT_LOG");
		catalog.getSchemas().add(schema);
		schema.getTables().add(table);
		table.getColumns().add("ID");
		table.getColumns().add("ROW_START");
		table.getColumns().add("ROW_END");
		table.getTemporalPeriods().add(new TemporalPeriod("SYSTEM_TIME").setPeriodType(TemporalPeriodType.SYSTEM_TIME)
				.setStartColumnName("ROW_START").setEndColumnName("ROW_END"));
		table.setSystemVersioning(new SystemVersioning().setPeriodName("SYSTEM_TIME")
				.setHistoryTableName("AUDIT_LOG_HISTORY").setTransactionIdColumnName("TRANSACTION_ID"));

		GenerateHtmlDocsCommand command = new GenerateHtmlDocsCommand();
		command.setCatalog(catalog);
		command.setOutputDirectory(outputDir);
		command.setMultiThread(false);
		command.run();

		String tablesHtml = Files.readString(new File(outputDir, "tables.html").toPath());
		assertTrue(tablesHtml.contains("AUDIT_LOG"));
		assertTrue(tablesHtml.contains("Temporal") || tablesHtml.contains("テンポラル"));

		Path tablePath;
		try (var paths = Files.list(new File(outputDir, "tables").toPath())) {
			tablePath = paths.filter(path -> path.getFileName().toString().contains("AUDIT_LOG")).findFirst()
					.orElseThrow();
		}
		String tableHtml = Files.readString(tablePath);
		assertTrue(tableHtml.contains("href=\"#Temporal\""));
		assertTrue(tableHtml.contains("id=\"Temporal\""));
		assertTrue(tableHtml.contains("SYSTEM_TIME"));
		assertTrue(tableHtml.contains("ROW_START"));
		assertTrue(tableHtml.contains("ROW_END"));
		assertTrue(tableHtml.contains("AUDIT_LOG_HISTORY"));
		assertTrue(tableHtml.contains("TRANSACTION_ID"));
	}

	@Test
	public void testNamedNotNullConstraintDocumentation() throws IOException {
		File outputDir = new File(testProjectDir, "named-not-null-html");
		Catalog catalog = new Catalog("CATALOG");
		Schema schema = new Schema("PUBLIC");
		Table table = new Table("CUSTOMERS");
		Column column = new Column("CUSTOMER_ID").setDataType(DataType.BIGINT).setNotNull(true);
		catalog.getSchemas().add(schema);
		schema.getTables().add(table);
		table.getColumns().add(column);
		table.getConstraints().add(new NotNullConstraint("NN_CUSTOMERS_CUSTOMER_ID", column).setNoInherit(true));

		GenerateHtmlDocsCommand command = new GenerateHtmlDocsCommand();
		command.setCatalog(catalog);
		command.setOutputDirectory(outputDir);
		command.setMultiThread(false);
		command.run();

		Path tablePath;
		try (var paths = Files.list(new File(outputDir, "tables").toPath())) {
			tablePath = paths.filter(path -> path.getFileName().toString().contains("CUSTOMERS")).findFirst()
					.orElseThrow();
		}
		String tableHtml = Files.readString(tablePath);
		assertTrue(tableHtml.contains("NN_CUSTOMERS_CUSTOMER_ID"));
		assertTrue(tableHtml.contains("NOT NULL Constraint") || tableHtml.contains("NOT NULL制約名"));
	}

	@Test
	public void testVectorDocumentation() throws IOException {
		File outputDir = new File(testProjectDir, "vector-html");
		Catalog catalog = new Catalog("CATALOG");
		Schema schema = new Schema("PUBLIC");
		Table table = new Table("DOCUMENTS");
		Column vector = new Column("EMBEDDING").setDataType(DataType.VECTOR).setVectorElementDataType(DataType.REAL)
				.setVectorDimension(768);
		Index index = new Index("IDX_DOCUMENTS_EMBEDDING", vector).setIndexType(IndexType.Vector)
				.setVectorDistanceType(VectorDistanceType.Cosine);
		catalog.getSchemas().add(schema);
		schema.getTables().add(table);
		table.getColumns().add(vector);
		table.getIndexes().add(index);

		GenerateHtmlDocsCommand command = new GenerateHtmlDocsCommand();
		command.setCatalog(catalog);
		command.setOutputDirectory(outputDir);
		command.setMultiThread(false);
		command.run();

		String tablesHtml = Files.readString(new File(outputDir, "tables.html").toPath());
		assertTrue(tablesHtml.contains("DOCUMENTS"));
		assertTrue(tablesHtml.contains("Vector") || tablesHtml.contains("ベクトル"));

		Path tablePath;
		try (var paths = Files.list(new File(outputDir, "tables").toPath())) {
			tablePath = paths.filter(path -> path.getFileName().toString().contains("DOCUMENTS")).findFirst()
					.orElseThrow();
		}
		String tableHtml = Files.readString(tablePath);
		assertTrue(tableHtml.contains("href=\"#Vector\""));
		assertTrue(tableHtml.contains("id=\"Vector\""));
		assertTrue(tableHtml.contains("EMBEDDING"));
		assertTrue(tableHtml.contains("REAL"));
		assertTrue(tableHtml.contains("768"));
		assertTrue(tableHtml.contains("IDX_DOCUMENTS_EMBEDDING"));
		assertTrue(tableHtml.contains("Cosine") || tableHtml.contains("COSINE"));
	}

}
