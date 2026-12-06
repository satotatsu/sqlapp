package com.sqlapp.data.db.dialect.postgres.sql;

import java.util.List;
import com.sqlapp.data.db.dialect.postgres.util.PostgresSqlBuilder;
import com.sqlapp.data.db.sql.AbstractSqlFactory;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.Table;

/**
 * Text COPY of the modeled writable columns. Advanced options remain on the
 * COPY builder.
 */
public class PostgresCopyFromFactory extends AbstractSqlFactory<Table, PostgresSqlBuilder> {
	static List<String> columns(Table table) {
		if (table == null || table.getName() == null || table.getName().isBlank())
			throw new IllegalArgumentException("COPY requires a named Schema table.");
		var columns = table.getColumns().stream()
				.filter(column -> column.getFormula() == null || column.getFormula().isEmpty())
				.map(column -> column.getName()).toList();
		if (!table.getColumns().isEmpty() && columns.isEmpty())
			throw new IllegalArgumentException("COPY requires at least one non-generated column.");
		return columns;
	}

	@Override
	public List<SqlOperation> createSql(Table table) {
		var columns = columns(table);
		var builder = new PostgresCopyFromBuilder(getDialect(),
				getOptions().isDecorateSchemaName() ? table.getSchemaName() : null, table.getName());
		columns.forEach(builder::column);
		return List.of(new SqlOperation(builder.build(), SqlType.COPY_FROM, table));
	}
}
