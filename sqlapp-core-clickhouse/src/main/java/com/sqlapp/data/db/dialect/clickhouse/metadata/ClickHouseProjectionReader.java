/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.clickhouse.metadata;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.clickhouse.util.ClickHouseDdlParser;
import com.sqlapp.data.db.metadata.ProjectionReader;
import com.sqlapp.data.parameter.ParametersContext;
import com.sqlapp.data.schemas.ProductVersionInfo;
import com.sqlapp.data.schemas.Projection;
import com.sqlapp.jdbc.ExResultSet;
import com.sqlapp.jdbc.sql.ResultSetNextHandler;

/**
 * Reads even unpopulated projections from CREATE DDL on 24.8, without
 * per-object queries.
 */
public class ClickHouseProjectionReader extends ProjectionReader {
	public ClickHouseProjectionReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Projection> doGetAll(Connection connection, ParametersContext context, ProductVersionInfo version) {
		List<Projection> result = new ArrayList<>();
		execute(connection, getSqlNodeCache().getString("tables.sql"), context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				String schema = getString(rs, "table_schema"), table = getString(rs, "table_name");
				String ddl = getString(rs, "create_table_query");
				if (ddl == null || ddl.isBlank())
					throw new SQLException("ClickHouse table definition unavailable: " + table);
				for (var declaration : ClickHouseDdlParser.projections(ddl)) {
					// Projection names are table-scoped; the shared collection is
					// schema-scoped. Escape the scoped ID to avoid name collisions.
					Projection projection = new Projection(scope(table) + "/" + scope(declaration.name()));
					projection.setSchemaName(schema).setTableSchemaName(schema).setTableName(table);
					projection.setStatement(declaration.body());
					projection.getSpecifics().put("clickhouse.name", declaration.name());
					result.add(projection);
				}
			}
		});
		return result;
	}

	private static String scope(String value) {
		return value.replace("~", "~0").replace("/", "~1");
	}
}
