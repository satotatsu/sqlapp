/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.test.jdbcclient;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.sqlapp.jdbc.client.WriteOptions;

/** Embedded SQLite coverage for sqlapp-jdbc (no Docker container required). */
class SqlappJdbcSqliteTest extends SqlappJdbcServerTest {

	private Path dbFile;

	@BeforeAll
	void startDatabase() throws Exception {
		dbFile = Files.createTempFile("sqlapp-jdbc-sqlite-", ".db");
		start("jdbc:sqlite:" + dbFile.toAbsolutePath(), "", "");
	}

	@AfterAll
	void cleanupFile() throws Exception {
		stop();
		if (dbFile != null) {
			Files.deleteIfExists(dbFile);
		}
	}

	/** SQLite has no native TIMESTAMP storage class (uses text/epoch). */
	@Override
	@Test
	void crudRoundTrip() {
		final Emp emp = new Emp(null, "C1", "日本語");
		client.insert(emp);
		assertNotNull(emp.id);
		final Emp read = find("C1");
		assertEquals(emp.id, read.id);
		assertEquals("日本語", read.name);
		assertEquals(0, emp.salary.compareTo(read.salary));
		read.name = "changed";
		client.update(read, WriteOptions.defaults().expectOne());
		assertEquals("changed", find("C1").name);
		client.delete(read, WriteOptions.defaults().expectOne());
		assertNull(find("C1"));
	}

	/** SQLite does not enforce VARCHAR(n) length constraints. */
	@Override
	@Test
	void mergeOnAUniqueKeyWithNullValues() {
		final WriteOptions byCode = WriteOptions.defaults().matchKey("code");
		final Emp emp = new Emp(null, "U1", null);
		emp.deptId = null;
		emp.salary = null;
		emp.hiredAt = null;
		client.merge(emp, byCode);
		final Emp inserted = find("U1");
		assertNotNull(inserted.id);
		assertNull(inserted.salary);
		client.merge(new Emp(null, "U1", "filled"), byCode);
		final Emp filled = find("U1");
		assertEquals(inserted.id, filled.id);
		assertEquals("filled", filled.name);
		assertEquals(1, filled.deptId);
		client.merge(emp, byCode);
		assertNull(find("U1").deptId);
		assertNull(find("U1").hiredAt);
	}
}
