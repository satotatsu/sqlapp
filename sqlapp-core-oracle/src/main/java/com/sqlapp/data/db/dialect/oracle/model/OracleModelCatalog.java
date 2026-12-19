/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.oracle.model;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Owner-local, set-based output metadata. All referenced columns exist in 12.2. */
final class OracleModelCatalog {
	record Shape(
			String name,
			String type,
			int bytes,
			Integer precision,
			Integer scale,
			boolean nullable,
			String semantics,
			int characters) {}

	static final class Output {
		String name, kind, marker;
		long id;
		boolean unsafe;
		final List<Shape> columns = new ArrayList<>();
		final List<String> keys = new ArrayList<>();
	}

	static Map<String, Output> read(Connection connection, List<String> names) throws SQLException {
		var result = new LinkedHashMap<String, Output>();
		var requested = names.stream().distinct().toList();
		for (int start = 0; start < requested.size(); start += 400) {
			var batch = requested.subList(start, Math.min(start + 400, requested.size()));
			String filter = String.join(",", java.util.Collections.nCopies(batch.size(), "?"));
			String query =
					"""
				SELECT o.object_name,o.object_type,o.object_id,c.comments,
				 CASE WHEN t.temporary='Y' OR t.iot_type IS NOT NULL OR t.nested='YES' OR t.secondary='Y'
				 OR EXISTS(SELECT 1 FROM user_mviews v WHERE v.mview_name=o.object_name)
				 OR EXISTS(SELECT 1 FROM user_external_tables e WHERE e.table_name=o.object_name)
				 OR EXISTS(SELECT 1 FROM user_triggers tr WHERE tr.table_name=o.object_name)
				 OR EXISTS(SELECT 1 FROM user_policies p WHERE p.object_name=o.object_name)
				 OR EXISTS(SELECT 1 FROM user_constraints k WHERE k.table_name=o.object_name AND k.constraint_type='R')
				 OR EXISTS(SELECT 1 FROM user_constraints fk JOIN user_constraints pk ON pk.constraint_name=fk.r_constraint_name
				  WHERE fk.constraint_type='R' AND fk.r_owner=USER AND pk.table_name=o.object_name)
				 OR EXISTS(SELECT 1 FROM user_tab_cols col WHERE col.table_name=o.object_name
				  AND(col.hidden_column='YES' OR col.virtual_column='YES' OR col.identity_column='YES' OR col.default_length>0 OR col.data_type_owner IS NOT NULL))
				 OR EXISTS(SELECT 1 FROM user_indexes ix WHERE ix.table_name=o.object_name AND (ix.index_type NOT IN('NORMAL','NORMAL/REV') OR ix.status<>'VALID'))
				 THEN 1 ELSE 0 END
				 FROM user_objects o LEFT JOIN user_tables t ON t.table_name=o.object_name
				 LEFT JOIN user_tab_comments c ON c.table_name=o.object_name
				 WHERE o.object_type IN('TABLE','VIEW','MATERIALIZED VIEW','SYNONYM','SEQUENCE','PROCEDURE','FUNCTION','PACKAGE','TYPE','CLUSTER')
				 AND o.object_name IN (
				"""
							+ filter
							+ ")";
			try (var s = connection.prepareStatement(query)) {
				for (int i = 0; i < batch.size(); i++) s.setString(i + 1, batch.get(i));
				try (var rows = s.executeQuery()) {
					while (rows.next()) {
						var out = new Output();
						out.name = rows.getString(1);
						out.kind = rows.getString(2);
						out.id = rows.getLong(3);
						out.marker = rows.getString(4);
						out.unsafe = rows.getBoolean(5);
						if (result.put(out.name, out) != null)
							throw new IllegalArgumentException(
									"Unsupported Oracle output namespace: " + out.name);
					}
				}
			}
			try (var s =
					connection.prepareStatement(
							"SELECT table_name,column_name,data_type,data_length,data_precision,data_scale,nullable,char_used,char_length FROM user_tab_columns WHERE table_name IN("
									+ filter
									+ ") ORDER BY table_name,column_id")) {
				for (int i = 0; i < batch.size(); i++) s.setString(i + 1, batch.get(i));
				try (var rows = s.executeQuery()) {
					while (rows.next()) {
						var out = result.get(rows.getString(1));
						if (out != null)
							out.columns.add(
									new Shape(
											rows.getString(2),
											rows.getString(3),
											rows.getInt(4),
											rows.getObject(5, Integer.class),
											rows.getObject(6, Integer.class),
											"Y".equals(rows.getString(7)),
											rows.getString(8),
											rows.getInt(9)));
					}
				}
			}
			try (var s =
					connection.prepareStatement(
							"SELECT k.table_name,c.column_name FROM user_constraints k JOIN user_cons_columns c ON c.constraint_name=k.constraint_name AND c.table_name=k.table_name WHERE k.constraint_type='P' AND k.status='ENABLED' AND k.validated='VALIDATED' AND k.deferrable='NOT DEFERRABLE' AND k.table_name IN("
									+ filter
									+ ") ORDER BY k.table_name,c.position")) {
				for (int i = 0; i < batch.size(); i++) s.setString(i + 1, batch.get(i));
				try (var rows = s.executeQuery()) {
					while (rows.next()) {
						var out = result.get(rows.getString(1));
						if (out != null) out.keys.add(rows.getString(2));
					}
				}
			}
		}
		return result;
	}
}
