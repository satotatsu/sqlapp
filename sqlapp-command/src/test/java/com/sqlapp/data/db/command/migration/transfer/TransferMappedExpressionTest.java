/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-command.
 */
package com.sqlapp.data.db.command.migration.transfer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.Map;
import java.util.UUID;

import org.hsqldb.jdbc.JDBCDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Column names mapped by a mapping file are also renamed in CHECK conditions
 * and index predicates of the created tables.
 */
class TransferMappedExpressionTest {
	@TempDir
	Path directory;

	private static JDBCDataSource database() {
		var source = new JDBCDataSource();
		source.setURL("jdbc:hsqldb:mem:" + UUID.randomUUID());
		source.setUser("SA");
		source.setPassword("");
		return source;
	}

	private static void sql(JDBCDataSource source, String... statements) throws SQLException {
		try (var connection = source.getConnection(); var statement = connection.createStatement()) {
			for (var sql : statements)
				statement.execute(sql);
		}
	}

	@Test
	void checksFollowMappedColumnNames() throws Exception {
		var source = database();
		var target = database();
		sql(source,
				"CREATE TABLE ITEMS(ID INTEGER NOT NULL PRIMARY KEY, QTY INTEGER CONSTRAINT CK_QTY CHECK (QTY > 0),"
						+ " STATUS CHAR(1), CONSTRAINT CK_STATUS CHECK (STATUS IN ('A', 'I') AND QTY < 1000))",
				"INSERT INTO ITEMS VALUES (1, 5, 'A')");
		Files.writeString(directory.resolve("mapping.yaml"), """
				formatVersion: 1
				tables:
				  ITEMS:
				    columns:
				      QTY: {name: QUANTITY}
				      STATUS: {name: "状態"}
				""");
		var job = Files.writeString(directory.resolve("transfer.yaml"),
				"formatVersion: 1\nsource: from\ntarget: to\ntables: [ITEMS]\nschemaMode: CREATE_MISSING\n"
						+ "mappingFile: mapping.yaml\n");
		var bindings = Map.of("from", source, "to", target);
		var service = new TransferJobExecutionService();
		var review = service.review(job, bindings, directory);
		var ddl = String.join("\n",
				review.prepared().schemaPreparation().statements().stream().map(s -> s.sql()).toList());
		// HSQLDB reads the conditions with qualified names; the column part is renamed.
		assertTrue(ddl.contains("ITEMS.QUANTITY>0") && ddl.contains("ITEMS.\"状態\""), ddl);
		assertFalse(ddl.contains("ITEMS.QTY") || ddl.contains("ITEMS.STATUS"), ddl);
		assertEquals(TransferJobExecutionService.Phase.COMPLETE, service.execute(review, bindings).phase());
		assertThrows(SQLException.class,
				() -> sql(target, "INSERT INTO ITEMS(ID, QUANTITY, \"状態\") VALUES (2, 0, 'A')"));
		assertThrows(SQLException.class,
				() -> sql(target, "INSERT INTO ITEMS(ID, QUANTITY, \"状態\") VALUES (3, 1, 'X')"));
		sql(target, "INSERT INTO ITEMS(ID, QUANTITY, \"状態\") VALUES (4, 1, 'I')");
	}
}
