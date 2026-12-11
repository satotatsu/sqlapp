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
import java.math.BigDecimal;
import java.math.BigInteger;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.*;

class HiRDBExtendedSqlTest {
	private String create(Object object) {
		return DialectHolder.defaultDialect.createSqlFactoryRegistry().createSql(object, SqlType.CREATE).getFirst()
				.getSqlText().replaceAll("\\s+", " ").trim();
	}

	@Test
	void sequenceUsesNativeOptionsAndRejectsRestart() {
		var sequence = new Sequence("SQLAPP_HIRDB_S").setDataType(DataType.INT);
		sequence.setStartValue(BigInteger.ONE);
		sequence.setMinValue(BigInteger.ONE);
		sequence.setMaxValue(BigInteger.valueOf(100));
		sequence.getSpecifics().put("hirdb.LOGINTERVAL", "5");
		var ddl = create(sequence);
		assertTrue(ddl.contains("AS INTEGER"), ddl);
		assertTrue(ddl.contains("LOG INTERVAL 5"), ddl);
		sequence.setLastValue(BigInteger.TEN);
		assertThrows(UnsupportedOperationException.class, () -> create(sequence));
	}

	@Test
	void sourceDefinitionIsExecutableAndBodyOnlyFails() {
		var procedure = new Procedure("P");
		procedure.setDefinition("CREATE PROCEDURE P() BEGIN RETURN; END");
		assertEquals("CREATE PROCEDURE P() BEGIN RETURN; END", create(procedure));
		procedure.setDefinition((String) null);
		procedure.setStatement("BEGIN RETURN; END");
		assertThrows(IllegalArgumentException.class, () -> create(procedure));
	}

	@Test
	void intervalEncodingCarriesAndRejectsLoss() {
		var year = new HiRDBIntervalJdbcTypeHandler(DataType.INTERVAL_YEAR_TO_DAY);
		var hour = new HiRDBIntervalJdbcTypeHandler(DataType.INTERVAL_HOUR_TO_SECOND);
		assertEquals(new BigDecimal("20101"), year.encode(year.decode(new BigDecimal("11301"))));
		assertEquals(new BigDecimal("20100"), hour.encode(hour.decode(new BigDecimal("16060"))));
		assertEquals("-010203.", hour.literal("PT-1H-2M-3S"));
		assertThrows(ArithmeticException.class, () -> hour.decode(new BigDecimal("1.5")));
		assertThrows(IllegalArgumentException.class, () -> hour.encode("PT0.1S"));
		assertThrows(IllegalArgumentException.class, () -> hour.decode(new BigDecimal("995960")));
	}

	@Test
	void alterAddsColumnWithNativeSyntaxAndRejectsNarrowing() {
		var original = new Table("T");
		original.getColumns().add(new Column("C").setDataType(DataType.VARCHAR).setLength(20));
		var target = original.clone();
		target.getColumns().add(new Column("N").setDataType(DataType.INT));
		var factory = DialectHolder.defaultDialect.createSqlFactoryRegistry().getSqlFactory(original, SqlType.ALTER);
		var ddl = factory.createDiffSql(original.diff(target));
		assertTrue(ddl.stream().anyMatch(x -> x.getSqlText().contains(" ADD N INT")), ddl.toString());
		target = original.clone();
		target.getColumns().getFirst().setLength(10);
		var difference = original.diff(target);
		assertThrows(UnsupportedOperationException.class, () -> factory.createDiffSql(difference));
	}
}
