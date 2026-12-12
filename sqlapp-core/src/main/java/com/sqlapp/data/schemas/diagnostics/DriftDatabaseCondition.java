/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.schemas.diagnostics;

import java.util.Objects;

/**
 * Database conditions of a drift match check.
 *
 * @param product         database product
 * @param expectedVersion version of the expected input, or {@code null}
 * @param actualVersion   version of the actual input, or {@code null}
 * @param source          {@code SCHEMA}, {@code OPTIONS} or
 *                        {@code SCHEMA_AND_OPTIONS}
 */
public record DriftDatabaseCondition(String product, String expectedVersion, String actualVersion,
		String source) {

	public DriftDatabaseCondition {
		Objects.requireNonNull(product, "product");
		Objects.requireNonNull(source, "source");
	}
}
