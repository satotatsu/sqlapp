package com.sqlapp.data.db.dialect.postgres.sql;

import java.util.List;
import com.sqlapp.data.db.dialect.postgres.util.PostgresSqlBuilder;
import com.sqlapp.data.db.sql.AbstractSqlFactory;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.Table;

/** Text COPY matching the default import projection. */
public class PostgresCopyToFactory extends AbstractSqlFactory<Table, PostgresSqlBuilder> {
	@Override
	public List<SqlOperation> createSql(Table table) {
		var columns = PostgresCopyFromFactory.columns(table);
		var builder = new PostgresCopyToBuilder(getDialect(),
				getOptions().isDecorateSchemaName() ? table.getSchemaName() : null, table.getName())
				.partitionedTable(table.getPartitioning() != null);
		columns.forEach(builder::column);
		return List.of(new SqlOperation(builder.build(), SqlType.COPY_TO, table));
	}
}
