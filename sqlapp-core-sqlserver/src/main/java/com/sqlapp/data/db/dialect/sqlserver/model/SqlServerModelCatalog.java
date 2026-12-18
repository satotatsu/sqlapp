/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.sqlserver.model;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import com.sqlapp.data.schemas.migration.MigrationModel;

/** Batched output, column, key and unsafe-feature catalog reads. */
final class SqlServerModelCatalog {
	record Shape(String name, String type, int length, int precision, int scale, boolean notNull, String collation) {
	}

	static final class Output {
		int schemaId, id;
		String schema, name, kind, marker;
		boolean unsafe, columnstore;
		final List<Shape> columns = new ArrayList<>();
		final List<String> keys = new ArrayList<>();
	}

	static Map<MigrationModel, Output> read(Connection connection, List<MigrationModel> models, String defaultSchema,
			int major) throws SQLException {
		var result = new LinkedHashMap<MigrationModel, Output>();
		var ids = new HashMap<Integer, Output>();
		for (int start = 0; start < models.size(); start += 400) {
			var batch = models.subList(start, Math.min(start + 400, models.size()));
			String values = java.util.stream.IntStream.range(0, batch.size()).mapToObj(i -> "(" + i + ",?,?)")
					.collect(java.util.stream.Collectors.joining(","));
			String query = "SELECT r.n,s.schema_id,s.name,o.object_id,o.name,o.type,CONVERT(nvarchar(4000),ep.value),"
					+ "CASE WHEN t.is_memory_optimized=1 OR t.temporal_type<>0 OR t.is_filetable=1 OR t.is_remote_data_archive_enabled=1"
					+ (major >= 14 ? " OR t.is_node=1 OR t.is_edge=1" : "")
					+ (major >= 16 ? " OR t.ledger_type<>0" : "")
					+ " OR v.is_schema_bound=1 OR EXISTS(SELECT 1 FROM sys.triggers tr WHERE tr.parent_id=o.object_id)"
					+ " OR EXISTS(SELECT 1 FROM sys.foreign_keys fk WHERE fk.parent_object_id=o.object_id OR fk.referenced_object_id=o.object_id)"
					+ " OR EXISTS(SELECT 1 FROM sys.security_predicates p WHERE p.target_object_id=o.object_id)"
					+ " OR EXISTS(SELECT 1 FROM sys.indexes ix WHERE ix.object_id=o.object_id AND (ix.ignore_dup_key=1 OR ix.is_disabled=1))"
					+ " THEN 1 ELSE 0 END FROM (VALUES " + values + ")r(n,schema_name,object_name)"
					+ " LEFT JOIN sys.schemas s ON s.name=r.schema_name LEFT JOIN sys.objects o ON o.schema_id=s.schema_id AND o.name=r.object_name"
					+ " LEFT JOIN sys.tables t ON t.object_id=o.object_id LEFT JOIN sys.sql_modules v ON v.object_id=o.object_id"
					+ " LEFT JOIN sys.extended_properties ep ON ep.class=1 AND ep.major_id=o.object_id AND ep.minor_id=0 AND ep.name=N'sqlapp.transform' ORDER BY r.n";
			try (var statement = connection.prepareStatement(query)) {
				int parameter = 1;
				for (var model : batch) {
					statement.setString(parameter++, model.schemaName() == null ? defaultSchema : model.schemaName());
					statement.setString(parameter++, model.name());
				}
				try (var rows = statement.executeQuery()) {
					while (rows.next()) {
						var model = batch.get(rows.getInt(1));
						var output = new Output();
						output.schemaId = rows.getInt(2);
						if (rows.wasNull())
							throw new IllegalArgumentException(
									"SQL Server output schema does not exist: " + model.schemaName());
						output.schema = rows.getString(3);
						output.id = rows.getInt(4);
						output.name = rows.getString(5);
						output.kind = rows.getString(6) == null ? null : rows.getString(6).strip();
						output.marker = rows.getString(7);
						output.unsafe = rows.getBoolean(8);
						if (output.id == 0)
							output.name = model.name();
						else if (ids.put(output.id, output) != null)
							throw new IllegalArgumentException("Several SQL Server models resolve to the same output");
						result.put(model, output);
					}
				}
			}
		}
		if (ids.isEmpty())
			return result;
		for (var batch : chunks(new ArrayList<>(ids.keySet()))) {
			String filter = batch.stream().map(String::valueOf).collect(java.util.stream.Collectors.joining(","));
			try (var statement = connection.createStatement();
					var rows = statement.executeQuery(
							"SELECT c.object_id,c.name,t.name,c.max_length,c.precision,c.scale,c.is_nullable,c.collation_name,"
									+ "CASE WHEN c.is_identity=1 OR c.is_computed=1 OR c.default_object_id<>0 OR c.is_filestream=1 OR c.is_sparse=1 OR c.is_column_set=1"
									+ " OR c.is_hidden=1 OR c.generated_always_type<>0 OR c.encryption_type IS NOT NULL OR t.is_user_defined=1 THEN 1 ELSE 0 END"
									+ " FROM sys.columns c JOIN sys.types t ON t.user_type_id=c.user_type_id WHERE c.object_id IN ("
									+ filter + ") ORDER BY c.object_id,c.column_id")) {
				while (rows.next()) {
					var output = ids.get(rows.getInt(1));
					output.columns.add(shape(rows, 2));
					output.unsafe |= rows.getBoolean(9);
				}
			}
			try (var statement = connection.createStatement();
					var rows = statement.executeQuery(
							"SELECT i.object_id,i.type,c.name FROM sys.indexes i LEFT JOIN sys.index_columns ic ON ic.object_id=i.object_id AND ic.index_id=i.index_id AND ic.key_ordinal>0"
									+ " LEFT JOIN sys.columns c ON c.object_id=ic.object_id AND c.column_id=ic.column_id WHERE i.object_id IN ("
									+ filter
									+ ") AND (i.is_primary_key=1 OR i.type=5) ORDER BY i.object_id,ic.key_ordinal")) {
				while (rows.next()) {
					var output = ids.get(rows.getInt(1));
					if (rows.getInt(2) == 5)
						output.columnstore = true;
					else if (rows.getString(3) != null)
						output.keys.add(rows.getString(3));
				}
			}
		}
		return result;
	}

	static List<Shape> stageColumns(Connection connection, String name) throws SQLException {
		var result = new ArrayList<Shape>();
		try (var statement = connection.prepareStatement(
				"SELECT c.name,t.name,c.max_length,c.precision,c.scale,c.is_nullable,c.collation_name FROM tempdb.sys.columns c JOIN tempdb.sys.types t ON t.user_type_id=c.user_type_id WHERE c.object_id=OBJECT_ID(?) ORDER BY c.column_id")) {
			statement.setString(1, "tempdb.." + name);
			try (var rows = statement.executeQuery()) {
				while (rows.next())
					result.add(shape(rows, 1));
			}
		}
		return result;
	}

	private static Shape shape(java.sql.ResultSet rows, int start) throws SQLException {
		return new Shape(rows.getString(start), rows.getString(start + 1), rows.getInt(start + 2),
				rows.getInt(start + 3), rows.getInt(start + 4), !rows.getBoolean(start + 5), rows.getString(start + 6));
	}

	private static List<List<Integer>> chunks(List<Integer> ids) {
		var result = new ArrayList<List<Integer>>();
		for (int i = 0; i < ids.size(); i += 400)
			result.add(ids.subList(i, Math.min(i + 400, ids.size())));
		return result;
	}
}
