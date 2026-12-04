package com.sqlapp.data.db.dialect.databricks.util;

import java.util.Objects;
import com.sqlapp.data.schemas.Column;

/**
 * Per-column VARIANT transport budgets, including nested VARIANT leaves. The
 * implementation caps depth and size to bound recursive client validation and
 * server-side tree reconstruction; native engine limits also apply.
 * 
 * @param maxDepth maximum depth, 1 through 64, with the root at zero
 * @param maxNodes maximum total nodes per VARIANT value, 1 through 16384
 */
public record DatabricksVariantLimits(int maxDepth, int maxNodes) {
	public static final DatabricksVariantLimits DEFAULT = new DatabricksVariantLimits(32, 1024);
	public static final String DEPTH_KEY = "databricks.variant.maxDepth";
	public static final String NODES_KEY = "databricks.variant.maxNodes";

	public DatabricksVariantLimits {
		if (maxDepth < 1 || maxDepth > 64)
			throw new IllegalArgumentException(DEPTH_KEY + " must be between 1 and 64 (root depth is zero)");
		if (maxNodes < 1 || maxNodes > 16384)
			throw new IllegalArgumentException(NODES_KEY + " must be between 1 and 16384 (including containers)");
	}

	/**
	 * Stores optional transport settings in the model; does not change database
	 * DDL.
	 */
	public Column applyTo(Column column) {
		Objects.requireNonNull(column, "column");
		if (!DatabricksTypes.containsVariant(DatabricksTypes.structure(column.getDataTypeName())))
			throw new IllegalArgumentException("VARIANT limits require a VARIANT column or a nested VARIANT leaf");
		column.getSpecifics().put(DEPTH_KEY, Integer.toString(maxDepth));
		column.getSpecifics().put(NODES_KEY, Integer.toString(maxNodes));
		return column;
	}

	/** Reads persisted overrides; absent settings retain the default budgets. */
	public static DatabricksVariantLimits from(Column column) {
		return new DatabricksVariantLimits(integer(column, DEPTH_KEY, DEFAULT.maxDepth),
				integer(column, NODES_KEY, DEFAULT.maxNodes));
	}

	private static int integer(Column column, String key, int fallback) {
		String value = column.getSpecifics().get(key);
		if (value == null)
			return fallback;
		try {
			if (!value.matches("[0-9]+"))
				throw new NumberFormatException();
			return Integer.parseInt(value);
		} catch (NumberFormatException e) {
			throw new IllegalArgumentException(key + " must be an integer; received: " + value, e);
		}
	}
}
