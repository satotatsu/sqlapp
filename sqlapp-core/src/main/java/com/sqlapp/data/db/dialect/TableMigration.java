/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import com.sqlapp.data.schemas.Table;

/** Explicit, offline conversion of a remapped table for a migration target. */
public final class TableMigration {
	private TableMigration() {
	}

	public enum Category {
		CONVERSION, LOST_GUARANTEE, DECISION_REQUIRED
	}

	public enum Check {
		NOT_APPLICABLE, VERIFIED, INDETERMINATE
	}

	public record Identity(String catalog, String schema, String table) {
		public static Identity of(Table table) {
			return new Identity(table.getCatalogName(), table.getSchemaName(), table.getName());
		}
	}

	public record Diagnostic(String ruleId, Category category, String conversionId, Identity source, Identity target,
			String definition, List<String> columns, String treatment, String reason, String action,
			Check staticCheck) {
		public Diagnostic {
			columns = List.copyOf(columns);
		}
	}

	public record Result(Table candidate, List<Diagnostic> diagnostics) {
		public Result {
			Objects.requireNonNull(candidate);
			diagnostics = List.copyOf(diagnostics);
		}
	}

	/** Neither source nor remapped table may be modified by a dialect rule. */
	public static Result convert(Table source, Table remapped, Dialect sourceDialect, Dialect target,
			Map<String, String> settings) {
		return Objects.requireNonNull(target).convertTableForMigration(Objects.requireNonNull(source),
				Objects.requireNonNull(remapped), sourceDialect, Map.copyOf(settings));
	}
}
