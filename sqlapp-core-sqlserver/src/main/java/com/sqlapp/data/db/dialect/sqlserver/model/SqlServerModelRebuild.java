/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.sqlserver.model;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Set-based, database-local dependency and loss inventory; never executes DDL.
 */
final class SqlServerModelRebuild {
	record Node(int id, String schema, String name, String kind, boolean restricted, boolean canDrop) {
	}

	private final Map<Integer, Node> nodes = new LinkedHashMap<>();
	private final Map<Integer, Set<Integer>> children = new HashMap<>();
	private final Map<Integer, List<String>> losses = new HashMap<>();

	static SqlServerModelRebuild read(Connection connection) throws SQLException {
		var result = new SqlServerModelRebuild();
		try (var statement = connection.createStatement(); var rows = statement.executeQuery("""
				SELECT o.object_id,s.name,o.name,o.type,
				 CASE WHEN m.is_schema_bound=1 OR OBJECTPROPERTYEX(o.object_id,'IsEncrypted')=1 THEN 1 ELSE 0 END,
				 CASE WHEN HAS_PERMS_BY_NAME(s.name,'SCHEMA','ALTER')=1 OR IS_MEMBER('db_ddladmin')=1
				 OR HAS_PERMS_BY_NAME(QUOTENAME(s.name)+N'.'+QUOTENAME(o.name),'OBJECT','CONTROL')=1 THEN 1 ELSE 0 END
				FROM sys.objects o JOIN sys.schemas s ON s.schema_id=o.schema_id
				LEFT JOIN sys.sql_modules m ON m.object_id=o.object_id
				WHERE o.is_ms_shipped=0 ORDER BY s.name,o.name
				""")) {
			while (rows.next()) {
				var node = new Node(rows.getInt(1), rows.getString(2), rows.getString(3), rows.getString(4).strip(),
						rows.getBoolean(5), rows.getBoolean(6));
				result.nodes.put(node.id(), node);
			}
		}
		// Three-part references to the current DB and unresolved local names may
		// have NULL referenced_id. Match them conservatively in native collation.
		try (var statement = connection.createStatement(); var rows = statement.executeQuery("""
				SELECT DISTINCT d.referencing_id,COALESCE(d.referenced_id,o.object_id)
				FROM sys.sql_expression_dependencies d LEFT JOIN sys.objects o
				 ON d.referenced_id IS NULL AND d.referenced_server_name IS NULL
				 AND (d.referenced_database_name IS NULL OR d.referenced_database_name=DB_NAME())
				 AND o.name=d.referenced_entity_name
				 AND (d.referenced_schema_name IS NULL OR SCHEMA_NAME(o.schema_id)=d.referenced_schema_name)
				WHERE d.referencing_class=1 AND d.referenced_class=1
				 AND NOT EXISTS(SELECT 1 FROM sys.objects owned WHERE owned.object_id=d.referencing_id
				  AND owned.parent_object_id=COALESCE(d.referenced_id,o.object_id) AND owned.type IN('C','D'))
				UNION
				SELECT object_id,OBJECT_ID(base_object_name) FROM sys.synonyms
				WHERE PARSENAME(base_object_name,4) IS NULL
				 AND (PARSENAME(base_object_name,3) IS NULL OR PARSENAME(base_object_name,3)=DB_NAME())
				""")) {
			while (rows.next()) {
				int child = rows.getInt(1), parent = rows.getInt(2);
				if (!rows.wasNull() && parent != child)
					result.children.computeIfAbsent(parent, ignored -> new LinkedHashSet<>()).add(child);
			}
		}
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery(
						"""
								SELECT object_id,(N'index '+name) COLLATE DATABASE_DEFAULT FROM sys.indexes WHERE is_primary_key=0 AND type NOT IN(0,5) AND name IS NOT NULL
								UNION ALL SELECT parent_object_id,(N'check constraint '+name) COLLATE DATABASE_DEFAULT FROM sys.check_constraints
								UNION ALL SELECT object_id,(N'statistics '+name) COLLATE DATABASE_DEFAULT FROM sys.stats WHERE user_created=1
								UNION ALL SELECT object_id,(N'owner '+USER_NAME(principal_id)) COLLATE DATABASE_DEFAULT FROM sys.objects WHERE principal_id IS NOT NULL
								UNION ALL SELECT DISTINCT i.object_id,N'physical storage/index options' COLLATE DATABASE_DEFAULT
								 FROM sys.indexes i JOIN sys.data_spaces d ON d.data_space_id=i.data_space_id
								 WHERE d.is_default=0 OR d.type='PS' OR i.fill_factor<>0 OR i.is_padded=1 OR i.allow_row_locks=0 OR i.allow_page_locks=0
								UNION ALL SELECT DISTINCT object_id,N'compression options' COLLATE DATABASE_DEFAULT FROM sys.partitions WHERE data_compression IN(1,2,4)
								UNION ALL SELECT object_id,N'table storage/lock escalation options' COLLATE DATABASE_DEFAULT FROM sys.tables WHERE lock_escalation<>0 OR large_value_types_out_of_row=1
								UNION ALL SELECT major_id,(N'extended property '+name+N' (column '+CONVERT(nvarchar(12),minor_id)+N')') COLLATE DATABASE_DEFAULT
								 FROM sys.extended_properties WHERE class=1 AND NOT(minor_id=0 AND name=N'sqlapp.transform')
								UNION ALL SELECT major_id,(N'permission '+state_desc+N' '+permission_name+N' for '+USER_NAME(grantee_principal_id)
								 +N' (column '+CONVERT(nvarchar(12),minor_id)+N')') COLLATE DATABASE_DEFAULT FROM sys.database_permissions WHERE class=1
								ORDER BY 1,2
								""")) {
			while (rows.next())
				result.losses.computeIfAbsent(rows.getInt(1), ignored -> new ArrayList<>()).add(rows.getString(2));
		}
		return result;
	}

	List<Node> dependentsFirst(int id) {
		var order = new ArrayList<Node>();
		visit(id, new LinkedHashSet<>(), new LinkedHashSet<>(), order);
		return List.copyOf(order);
	}

	private void visit(int id, Set<Integer> visiting, Set<Integer> done, List<Node> order) {
		if (done.contains(id))
			return;
		if (!visiting.add(id))
			throw new IllegalArgumentException("SQL Server rebuild dependency cycle at object " + id);
		for (int child : children.getOrDefault(id, Set.of()))
			visit(child, visiting, done, order);
		visiting.remove(id);
		var node = nodes.get(id);
		if (node == null)
			throw new IllegalArgumentException("SQL Server rebuild dependency metadata is incomplete: " + id);
		done.add(id);
		order.add(node);
	}

	List<String> losses(Node node) {
		return losses.getOrDefault(node.id(), List.of());
	}
}
