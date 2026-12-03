/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.clickhouse.model;

import static org.junit.jupiter.api.Assertions.*;
import java.io.*;
import java.sql.SQLException;
import java.util.List;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.dialect.clickhouse.DialectHolder;
import com.sqlapp.jdbc.bulk.MigrationModelFailures;

class ClickHouseModelPublicationExceptionTest {
	@Test
	void reportsKeepRecoveryEvidenceWithoutDriverValues() {
		var executor = new ClickHouseMigrationModelExecutor(DialectHolder.defaultDialect);
		var details = new ClickHouseModelPublicationException.Details(
				ClickHouseModelPublicationException.State.UNCERTAIN, "`db`.`target`", "old-uuid", "new-uuid",
				"`db`.`stage`",
				List.of(new ClickHouseModelPublicationException.RetainedStage("`db`.`stage`", "new-uuid", null)));
		var failure = new ClickHouseModelPublicationException(details,
				new SQLException("secret-user-value", "08006", 777));
		String message = MigrationModelFailures.describe(failure, executor);
		for (String evidence : List.of("UNCERTAIN", "old-uuid", "new-uuid", "`db`.`stage`"))
			assertTrue(message.contains(evidence), message);
		assertFalse(message.contains("secret-user-value"), message);
		assertEquals("08006", failure.getSQLState());
		assertEquals(777, failure.getErrorCode());
		var cleanup = new ClickHouseModelPublicationException(details,
				new SQLException("cleanup wrapper", new SQLException("secret-user-value", "08006", 778)));
		assertEquals("08006", cleanup.getSQLState());
		assertEquals(778, cleanup.getErrorCode());
		assertFalse(MigrationModelFailures.describe(new SQLException("secret-user-value", "08006"), executor)
				.contains("secret-user-value"));
	}

	@Test
	void jdbcExceptionSerializationRetainsStructuredRecoveryFields() throws Exception {
		var details = new ClickHouseModelPublicationException.Details(
				ClickHouseModelPublicationException.State.PUBLISHED_CLEANUP_FAILED, "`db`.`target`", "old-uuid",
				"new-uuid", "`db`.`stage`",
				List.of(new ClickHouseModelPublicationException.RetainedStage("`db`.`stage`", "new-uuid", "old-uuid")));
		var failure = new ClickHouseModelPublicationException(details, new SQLException("cleanup failed"));
		var bytes = new ByteArrayOutputStream();
		try (var writer = new ObjectOutputStream(bytes)) {
			writer.writeObject(failure);
		}
		try (var reader = new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
			assertEquals(details, ((ClickHouseModelPublicationException) reader.readObject()).details());
		}
	}
}
