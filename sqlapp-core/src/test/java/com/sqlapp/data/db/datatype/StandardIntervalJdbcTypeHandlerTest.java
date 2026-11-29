package com.sqlapp.data.db.datatype;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.schemas.Column;

class StandardIntervalJdbcTypeHandlerTest {
	@Test
	void omittedFractionalPrecisionMatchesTheCodecForALimitedScale() {
		var handler = new StandardIntervalJdbcTypeHandler(DataType.INTERVAL_DAY_TO_SECOND, 1, 9, 3);
		var column = new Column("C").setDataType(DataType.INTERVAL_DAY_TO_SECOND);

		assertEquals(new IntervalPrecision(2, 3), handler.intervalPrecision(column));
		assertEquals("DAY(2) TO SECOND(3)", handler.codec(column).qualifier());
	}

	@Test
	void omittedFractionalPrecisionDefaultsToSixWhenAllowed() {
		var handler = new StandardIntervalJdbcTypeHandler(DataType.INTERVAL_DAY_TO_SECOND, 1, 9, 9);
		var column = new Column("C").setDataType(DataType.INTERVAL_DAY_TO_SECOND);

		assertEquals(new IntervalPrecision(2, 6), handler.intervalPrecision(column));
		assertEquals("DAY(2) TO SECOND(6)", handler.codec(column).qualifier());
	}

	@Test
	void omittedLeadingPrecisionStaysWithinTheSupportedRange() {
		var column = new Column("C").setDataType(DataType.INTERVAL_DAY_TO_SECOND);

		var wide = new StandardIntervalJdbcTypeHandler(DataType.INTERVAL_DAY_TO_SECOND, 3, 9, 6);
		assertEquals(new IntervalPrecision(3, 6), wide.intervalPrecision(column));
		assertEquals("DAY(3) TO SECOND(6)", wide.codec(column).qualifier());

		var narrow = new StandardIntervalJdbcTypeHandler(DataType.INTERVAL_DAY_TO_SECOND, 1, 1, 6);
		assertEquals(new IntervalPrecision(1, 6), narrow.intervalPrecision(column));
		assertEquals("DAY(1) TO SECOND(6)", narrow.codec(column).qualifier());
	}

	@Test
	void explicitPrecisionOutsideTheRangeIsStillRejected() {
		var handler = new StandardIntervalJdbcTypeHandler(DataType.INTERVAL_DAY_TO_SECOND, 3, 9, 6);
		var column = new Column("C").setDataType(DataType.INTERVAL_DAY_TO_SECOND).setLength(2L);
		assertThrows(IllegalArgumentException.class, () -> handler.codec(column));
	}

	@Test
	void minimumAboveMaximumIsRejected() {
		assertThrows(IllegalArgumentException.class,
				() -> new StandardIntervalJdbcTypeHandler(DataType.INTERVAL_DAY_TO_SECOND, 5, 4, 6));
	}
}
