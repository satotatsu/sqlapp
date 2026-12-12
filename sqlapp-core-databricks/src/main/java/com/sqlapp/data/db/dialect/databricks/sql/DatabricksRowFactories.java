/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.databricks.sql;

import java.util.List;
import com.sqlapp.data.db.dialect.databricks.util.DatabricksSqlBuilder;
import com.sqlapp.data.db.sql.*;
import com.sqlapp.data.schemas.*;

/**
 * Literal row migration SQL composed from the shared column selection and CRUD
 * factories.
 */
public final class DatabricksRowFactories {
	private DatabricksRowFactories() {
	}

	private abstract static class RowFactory extends SimpleSqlFactory<Object, DatabricksSqlBuilder> {
		protected abstract SqlType operation();

		@Override
		public List<SqlOperation> createSql(Object object) {
			if (object instanceof RowCollection rows) {
				var result = new java.util.ArrayList<SqlOperation>();
				for (Row row : rows)
					result.addAll(render(row));
				return result;
			}
			if (!(object instanceof Row row))
				throw new IllegalArgumentException("Expected a Databricks row or row collection");
			return render(row);
		}

		private List<SqlOperation> render(Row row) {
			if (row.getTable() == null)
				throw new IllegalArgumentException("Databricks row SQL requires an owning table");
			Table table = row.getTable();
			DatabricksDmlSupport.validate(table, getDialect());
			if (operation() != SqlType.INSERT) {
				var key = table.getPrimaryKeyConstraint();
				if (key == null || key.getColumns().isEmpty())
					throw new IllegalArgumentException("Databricks row UPDATE/DELETE requires a modeled primary key");
				for (var column : key.getColumns())
					if (row.get(column.getName()) == null)
						throw new IllegalArgumentException("Databricks row key must be non-null: " + column.getName());
			}
			AbstractTableFactory<?> factory;
			if (operation() == SqlType.INSERT) {
				factory = new DatabricksInsertFactory() {
					@Override
					protected SqlSignature createSqlSignature(Table t) {
						return new SqlSignature(t, List.of(row));
					}

					@Override
					protected String getValueDefinitionForInsert(Column column, SqlSignature signature) {
						return getValueDefinitionForInsert(row, column);
					}
				};
			} else if (operation() == SqlType.UPDATE) {
				factory = new UpdateFactory() {
					@Override
					protected SqlSignature createSqlSignature(Table t) {
						return new SqlSignature(t, List.of(row));
					}

					@Override
					protected String getValueDefinitionForUpdate(Column column) {
						return getValueDefinitionForUpdate(row, column);
					}

					@Override
					protected String getColumnParameterExpression(Column column, String defaultValue) {
						return getDialect().getSqlValueDefinition(column, row.get(column));
					}
				};
			} else {
				factory = new DeleteFactory() {
					@Override
					protected SqlSignature createSqlSignature(Table t) {
						return new SqlSignature(t, List.of(row));
					}

					@Override
					protected String getColumnParameterExpression(Column column, String defaultValue) {
						return getDialect().getSqlValueDefinition(column, row.get(column));
					}
				};
			}
			factory.setSqlFactoryRegistry(getSqlFactoryRegistry());
			factory.setDialect(getDialect());
			factory.setOptions(getOptions());
			factory.setTableOptions(getTableOptions());
			return factory.createSql(table);
		}
	}

	/** INSERT for State.Added. */
	public static class Insert extends RowFactory {
		@Override
		protected SqlType operation() {
			return SqlType.INSERT;
		}
	}

	/** Keyed UPDATE for State.Modified. */
	public static class Update extends RowFactory {
		@Override
		protected SqlType operation() {
			return SqlType.UPDATE;
		}
	}

	/** Keyed DELETE for State.Deleted. */
	public static class Delete extends RowFactory {
		@Override
		protected SqlType operation() {
			return SqlType.DELETE;
		}
	}
}
