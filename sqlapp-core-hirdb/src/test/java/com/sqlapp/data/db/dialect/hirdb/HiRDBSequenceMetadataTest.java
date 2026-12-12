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

import static com.sqlapp.data.db.dialect.hirdb.FakeJdbc.row;
import static org.junit.jupiter.api.Assertions.*;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.datatype.DataType;

class HiRDBSequenceMetadataTest {
	@Test
	void readsPaddedTypesAndParenthesizedPrecisionInOneQuery() {
		var calls = new AtomicInteger();
		var connection = FakeJdbc
				.connection(calls, new ArrayList<>(),
						sql -> List.of(row("SEQUENCE_SCHEMA", "APP", "SEQUENCE_NAME", "I", "DATA_TYPE",
								"INTEGER                 ", "DATA_LENGTH", null, "START_VALUE", " 7 ", "INCREMENT", "3",
								"MINIMUM_VALUE", "NO MINVALUE   ", "MAXIMUM_VALUE", "NO MAXVALUE   ", "CYCLE_OPTION",
								"N", "LOGINTERVAL", "1", "PUBLIC_USAGE", null, "RDAREA_NAME", null),
								row("SEQUENCE_SCHEMA", "APP", "SEQUENCE_NAME", "D", "DATA_TYPE",
										"DECIMAL                 ", "DATA_LENGTH", "(18, 0)", "START_VALUE", "8",
										"INCREMENT", "-2", "MINIMUM_VALUE", "1", "MAXIMUM_VALUE", "100", "CYCLE_OPTION",
										"Y", "LOGINTERVAL", "1", "PUBLIC_USAGE", "Y", "RDAREA_NAME", "RD1")));
		var sequences = DialectHolder.defaultDialect.getCatalogReader().getSchemaReader().getSequenceReader()
				.getAll(connection);
		assertEquals(1, calls.get());
		assertEquals(2, sequences.size());
		assertEquals(DataType.INT, sequences.getFirst().getDataType());
		assertEquals(BigInteger.valueOf(7), sequences.getFirst().getStartValue());
		assertNull(sequences.getFirst().getMinValue());
		assertNull(sequences.getFirst().getMaxValue());
		assertEquals(18, sequences.getLast().getPrecision());
		assertTrue(sequences.getLast().isCycle());
		assertNull(sequences.getLast().getLastValue());
	}

	@Test
	void rejectsMalformedOrNonzeroScalePrecision() {
		for (String precision : List.of("(18, 2)", "(0, 0)", "(39, 0)", "(18, 0", "18, 0)")) {
			var connection = FakeJdbc.connection(new AtomicInteger(), new ArrayList<>(),
					sql -> List.of(row("SEQUENCE_SCHEMA", "APP", "SEQUENCE_NAME", "D", "DATA_TYPE", "DECIMAL",
							"DATA_LENGTH", precision)));
			var failure = assertThrows(RuntimeException.class, () -> DialectHolder.defaultDialect.getCatalogReader()
					.getSchemaReader().getSequenceReader().getAll(connection), precision);
			assertInstanceOf(java.sql.SQLException.class, failure.getCause());
		}
	}
}
