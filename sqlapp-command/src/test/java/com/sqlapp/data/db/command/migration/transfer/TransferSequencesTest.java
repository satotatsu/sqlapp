/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-command.
 */
package com.sqlapp.data.db.command.migration.transfer;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.math.BigInteger;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.schemas.Sequence;

class TransferSequencesTest {
	private static Sequence sequence(long increment, Long min, Long max, boolean cycle, Long next) {
		final var sequence = new Sequence("seq");
		sequence.setIncrementBy(BigInteger.valueOf(increment));
		sequence.setMinValue(min == null ? null : BigInteger.valueOf(min));
		sequence.setMaxValue(max == null ? null : BigInteger.valueOf(max));
		sequence.setCycle(cycle);
		sequence.setLastValue(next == null ? null : BigInteger.valueOf(next));
		return sequence;
	}

	@Test
	void equalDefinitionsDoNotDiffer() {
		assertEquals(List.of(), TransferSequences.differences(sequence(1, 1L, Long.MAX_VALUE, false, 100L),
				sequence(1, 1L, Long.MAX_VALUE, false, 1L)));
	}

	@Test
	void defaultLimitsBeyondBigintAreTheSame() {
		// Oracle's default MAXVALUE against PostgreSQL's, and SQL Server's BIGINT
		// minimum.
		final var oracle = sequence(1, 1L, null, false, 10L);
		oracle.setMaxValue(new BigInteger("9999999999999999999999999999"));
		assertEquals(List.of(),
				TransferSequences.differences(oracle, sequence(1, Long.MIN_VALUE, Long.MAX_VALUE, false, 1L)));
	}

	@Test
	void incrementLimitAndCycleDifferencesAreListed() {
		assertEquals(
				List.of("INCREMENT BY 1 (source 10)", "MAXVALUE 1000 (source 9223372036854775807)",
						"CYCLE (source NO CYCLE)"),
				TransferSequences.differences(sequence(10, 1L, Long.MAX_VALUE, false, 100L),
						sequence(1, 1L, 1000L, true, 1L)));
	}

	@Test
	void aLimitBehindTheSourceSeriesIsNamed() {
		assertEquals(List.of("MAXVALUE 2147483647 is below the source's next value 3000000000"),
				TransferSequences.differences(sequence(1, 1L, Long.MAX_VALUE, false, 3_000_000_000L),
						sequence(1, 1L, (long) Integer.MAX_VALUE, false, 1L)));
		assertEquals(List.of("MINVALUE -100 (source -9223372036854775808)"), TransferSequences
				.differences(sequence(-1, Long.MIN_VALUE, -1L, false, -10L), sequence(-1, -100L, -1L, false, -1L)));
	}

	@Test
	void unreportedLimitsAreNotCompared() {
		assertEquals(List.of(), TransferSequences.differences(sequence(1, 1L, 1000L, false, 10L),
				sequence(1, null, null, false, null)));
	}
}
