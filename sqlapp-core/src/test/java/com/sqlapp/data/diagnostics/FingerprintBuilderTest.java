/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.diagnostics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

class FingerprintBuilderTest {
	@Test
	void legacyEncodingMatchesTheShippedFormat() {
		final FingerprintBuilder builder = new FingerprintBuilder().addLegacy(12L).addLegacy(null).addLegacy("ü")
				.addLegacy(List.of(1L, 2L)).addLegacy(true);
		assertEquals("2:12;4:null;1:ü;6:[1, 2];4:true;", builder.toString());
	}

	@Test
	void typedEncodingDistinguishesNullFromText() {
		assertNotEquals(new FingerprintBuilder().addNull().sha256(), new FingerprintBuilder().add("null").sha256());
		assertNotEquals(new FingerprintBuilder().add(1L).sha256(), new FingerprintBuilder().add("1").sha256());
		assertNotEquals(new FingerprintBuilder().startList(1).add("a").sha256(),
				new FingerprintBuilder().add("a").sha256());
		assertEquals("S1:a;I2:10;B1;N;L0;M0;", new FingerprintBuilder().add("a").add(10L).add(true).addNull()
				.startList(0).startMap(0).toString());
	}

	@Test
	void digestFormat() {
		final String value = FingerprintBuilder.sha256(new byte[0]);
		assertEquals("sha256:e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", value);
		assertTrue(new FingerprintBuilder().add("x").sha256().matches("sha256:[0-9a-f]{64}"));
	}
}
