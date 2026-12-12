/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.schemas.diagnostics;

import java.util.Objects;

/**
 * Database conditions the diagnostics assumed.
 *
 * @param product       database product
 * @param beforeVersion version of the before input
 * @param afterVersion  version of the after input
 * @param source        where the values came from: SCHEMA, OPTIONS or both
 */
public record DatabaseCondition(String product, String beforeVersion, String afterVersion, String source) {
	public DatabaseCondition {
		Objects.requireNonNull(product, "product");
		Objects.requireNonNull(source, "source");
	}
}
