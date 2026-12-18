/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-hirdb.
 *
 * sqlapp-core-hirdb is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-hirdb is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-hirdb.  If not, see <http://www.gnu.org/licenses/>.
 */
package com.sqlapp.data.db.dialect.hirdb;

import static org.junit.jupiter.api.Assertions.*;
import java.util.*;
import java.nio.file.*;
import java.nio.charset.*;
import java.time.Duration;
import java.io.IOException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.schemas.*;

class HiRDBNativeLoadTest {
	@TempDir
	Path temporary;

	static Table table() {
		var t = new Table("SQLAPP_HIRDB_NATIVE_LOAD").setSchemaName("USER1");
		t.getColumns().add(new Column("ID").setDataType(DataType.INT).setNotNull(true));
		t.getColumns().add(new Column("TXT").setDataType(DataType.VARCHAR).setLength(100));
		return t;
	}

	static void row(Table t, int id, String text) {
		var r = t.getRows().newElement();
		r.put("ID", id);
		r.put("TXT", text);
		t.getRows().add(r);
	}

	@Test
	void preparesQuotedJapaneseAndNullWithRollbackControl() throws Exception {
		var t = table();
		row(t, 1, "日本語, \"quoted\"");
		row(t, 2, null);
		var p = HiRDBNativeLoad.prepare(t, temporary.resolve("package"), Charset.forName("Shift_JIS"));
		var text = Files.readString(p.input(), Charset.forName("Shift_JIS"));
		assertTrue(text.contains("日本語, \"\"quoted\"\""));
		assertTrue(text.endsWith("2,\n"));
		assertTrue(Files.readString(p.control()).contains("dataerr=rollback lengover=err"));
		assertTrue(Files.readString(p.control()).contains("maxreclen=32"));
		assertEquals(2, p.suppliedRows());
		assertFalse(p.supportsCallerTransactionAtomicity());
		var args = p.command(Path.of("pdload.exe"));
		assertTrue(args.contains("-e"));
		assertFalse(args.contains("-d"));
		assertEquals("a", args.get(args.indexOf("-l") + 1));
		assertThrows(IOException.class,
				() -> HiRDBNativeLoad.prepare(t, temporary.resolve("package"), Charset.forName("Shift_JIS")));
	}

	@Test
	void rejectsEmptyUnmappableOrOverlengthValues() throws Exception {
		int n = 0;
		for (var value : List.of("", "*", "a\nb", "😀", "x".repeat(101))) {
			var t = table();
			row(t, 1, value);
			Path dir = temporary.resolve("bad" + (n++));
			assertThrows(IOException.class, () -> HiRDBNativeLoad.prepare(t, dir, Charset.forName("Shift_JIS")));
		}
	}

	@Test
	void artifactsAreFingerprintedAndCredentialsNeverEnterArguments() throws Exception {
		var t = table();
		row(t, 1, "ok");
		var p = HiRDBNativeLoad.prepare(t, temporary.resolve("package"), StandardCharsets.UTF_8);
		var env = Map.of("PDDIR", "installation", "PDUSER", "USER/PASSWORD");
		assertFalse(p.command(Path.of("pdload.exe")).toString().contains("PASSWORD"));
		Files.writeString(p.input(), "changed");
		assertThrows(IOException.class, () -> p.execute(Path.of("must-not-run.exe"), env, Duration.ofSeconds(1)));
		assertFalse(Files.exists(p.control().resolveSibling("pdload.log")));
	}

	@Test
	void rejectsUnsupportedColumnAndInvalidNativeIdentifier() {
		var t = table();
		t.setName("mixedName");
		assertThrows(IllegalArgumentException.class,
				() -> HiRDBNativeLoad.prepare(t, temporary.resolve("x"), StandardCharsets.UTF_8));
		t.setName("T");
		t.getColumns().add(new Column("U").setDataType(DataType.STRUCT));
		assertThrows(UnsupportedOperationException.class,
				() -> HiRDBNativeLoad.prepare(t, temporary.resolve("y"), StandardCharsets.UTF_8));
		assertFalse(Files.exists(temporary.resolve("y")));
	}

	@Test
	void maxRecordLengthUsesKilobytesAndProcessFailureCannotBeRetried() throws Exception {
		var t = table();
		t.getColumns().get("TXT").setLength(20000);
		t.getColumns().add(new Column("TXT2").setDataType(DataType.VARCHAR).setLength(20000));
		var row = t.getRows().newElement();
		row.put("ID", 1);
		row.put("TXT", "x".repeat(20000));
		row.put("TXT2", "y".repeat(20000));
		t.getRows().add(row);
		var plan = HiRDBNativeLoad.prepare(t, temporary.resolve("large"), StandardCharsets.UTF_8);
		assertTrue(Files.readString(plan.control()).contains("maxreclen=40"));
		var executable = Path.of(System.getProperty("java.home"), "bin",
				System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java");
		// Java rejects pdload's -e argument: verify process failures propagate as
		// failed results and never turn into automatic duplicate-load retries.
		var env = Map.of("PDDIR", "unused", "PDUSER", "unused");
		var result = plan.execute(executable, env, Duration.ofSeconds(10));
		assertFalse(result.completed());
		assertFalse(result.timedOut());
		assertTrue(Files.exists(result.log()));
		assertThrows(IOException.class, () -> plan.execute(executable, env, Duration.ofSeconds(10)));
	}

}
