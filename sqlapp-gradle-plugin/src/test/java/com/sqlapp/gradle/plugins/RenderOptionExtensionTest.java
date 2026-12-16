/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.gradle.plugins;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;

import org.gradle.testfixtures.ProjectBuilder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.sqlapp.data.db.command.html.GenerateHtmlDocsCommand;
import com.sqlapp.data.db.command.html.HighlightMethod;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.schemas.Catalog;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.gradle.plugins.extension.RenderOptionExtension;

class RenderOptionExtensionTest {

	@Test
	void taskMapsRenderSettingsAndGeneratesLicensedLocalAssets(@TempDir Path output) throws Exception {
		var project = ProjectBuilder.builder().build();
		project.getPluginManager().apply(DbPlugin.class);
		var task = (GenerateHtmlDocsTask) project.getTasks().getByName("generateHtmlDocs");
		var options = project.getObjects().newInstance(RenderOptionExtension.class);
		options.getHighlightMethod().set(HighlightMethod.Highlight);
		options.getHideColumns().set(java.util.List.of("Remarks"));
		task.getRenderOptions().set(options);
		var command = new GenerateHtmlDocsCommand();
		task.beforeRun(command);
		assertEquals(HighlightMethod.Highlight, command.getRenderOptions().getHighlightMethod());
		assertArrayEquals(new String[] { "Remarks" }, command.getRenderOptions().getHideColumns());
		Catalog catalog = new Catalog("DB");
		Schema schema = new Schema("PUBLIC");
		Table table = new Table("ORDERS");
		table.getColumns().add(new Column("ID").setDataType(DataType.INT));
		schema.getTables().add(table);
		catalog.getSchemas().add(schema);
		Path snapshot = output.resolve("catalog.xml");
		catalog.writeXml(snapshot.toFile());
		command.setTargetFile(snapshot.toFile());
		command.setOutputDirectory(output.toFile());
		command.setMultiThread(false);
		command.run();
		assertTrue(Files.isRegularFile(output.resolve("assets/highlight.js/11.11.1/highlight.min.js")));
		assertTrue(Files.isRegularFile(output.resolve("assets/highlight.js/11.11.1/LICENSE")));
		assertTrue(Files.isRegularFile(output.resolve("assets/NOTICE.txt")));
	}
}
