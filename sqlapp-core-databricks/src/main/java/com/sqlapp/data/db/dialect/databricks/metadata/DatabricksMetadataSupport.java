package com.sqlapp.data.db.dialect.databricks.metadata;

import java.util.*;
import com.sqlapp.data.parameter.ParametersContext;

final class DatabricksMetadataSupport {
	private DatabricksMetadataSupport() {
	}

	static void normalize(ParametersContext p) {
		for (String key : List.of("catalogName", "schemaName", "tableName", "constraintName", "functionName",
				"columnName")) {
			Object v = p.get(key);
			if (v instanceof String s)
				p.put(key, s.toLowerCase(Locale.ROOT));
			else if (v instanceof Collection<?> values)
				p.put(key, values.stream().map(x -> x instanceof String s ? s.toLowerCase(Locale.ROOT) : x).toList());
		}
	}
}
