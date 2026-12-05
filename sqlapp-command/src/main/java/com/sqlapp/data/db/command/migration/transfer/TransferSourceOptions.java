/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.command.migration.transfer;

import java.util.*;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.schemas.Schema;

/**
 * Projects opt-in source semantics while retaining an untouched input snapshot.
 */
final class TransferSourceOptions {
	private TransferSourceOptions() {
	}

	static Schema project(Schema source, Dialect dialect, TransferJobConfiguration configuration) {
		var options = configuration.sourceOptions();
		if (options == null)
			return source;
		if (options.clickhouse() == null || !"ClickHouse".equals(dialect.getProductName()))
			throw new IllegalArgumentException("sourceOptions.clickhouse requires a ClickHouse source");
		Schema candidate = source.clone();
		var settings = Map.of("stringType", options.clickhouse().stringType().name());
		for (var table : candidate.getTables())
			for (int i = 0; i < table.getColumns().size(); i++) {
				var converted = dialect.projectMigrationSourceColumn(table.getColumns().get(i), settings);
				table.getColumns().set(i, converted);
			}
		return candidate;
	}

	static List<String> warnings(Schema source, TransferJobConfiguration configuration) {
		if (configuration.sourceOptions() == null
				|| configuration.sourceOptions().clickhouse().stringType() != TransferJobConfiguration.StringType.TEXT)
			return List.of();
		List<String> result = new ArrayList<>();
		for (var table : source.getTables())
			for (var column : table.getColumns()) {
				String nativeType = Objects.toString(column.getDataTypeName(), "");
				if (!"true".equals(column.getSpecifics().get("clickhouse.string_text"))
						&& nativeType.contains("String"))
					result.add("[CH_SOURCE_TEXT_NOT_APPLIED] " + table.getName() + "." + column.getName()
							+ ": FixedString and nested String retain native binary semantics");
			}
		return List.copyOf(result);
	}
}
