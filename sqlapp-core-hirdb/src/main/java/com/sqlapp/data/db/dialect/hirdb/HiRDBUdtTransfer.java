/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-hirdb.
 *
 * sqlapp-core-hirdb is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-hirdb is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-hirdb.  If not, see <http://www.gnu.org/licenses/>.
 */
package com.sqlapp.data.db.dialect.hirdb;

import java.sql.*;
import java.util.*;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.schemas.*;
import com.sqlapp.data.schemas.Type;

/**
 * JDBC transfer through public attribute projections and native zero-argument
 * constructors.
 */
public final class HiRDBUdtTransfer {
	private HiRDBUdtTransfer() {
	}

	/**
	 * Committed copy counts; count verification does not imply an independent value
	 * fingerprint.
	 * 
	 * @param copiedRows       number of inserted and populated rows
	 * @param targetRowsBefore initial destination count
	 * @param targetRowsAfter  destination count verified before commit
	 */
	public record Result(long copiedRows, long targetRowsBefore, long targetRowsAfter) {
	}

	private static final class Node {
		Column column;
		String path, constructor;
		Type type;
		Node parent;
		int position;
		final List<Node> children = new ArrayList<>();

		boolean udt() {
			return type != null;
		}

		boolean active(Object[] row) {
			return parent == null || parent.active(row) && !Boolean.TRUE.equals(row[parent.position]);
		}
	}

	/**
	 * Copies a canonical table into a distinct destination table. The destination
	 * connection must be idle in auto-commit mode: this method owns one
	 * transaction, rolls it back on failure, and restores auto-commit after a
	 * successful rollback. Public constructors/attributes and a non-null scalar
	 * primary key are required. Lob values are materialized one row at a time.
	 * Source consistency and exclusive destination ownership remain caller
	 * responsibilities. Type catalog checks are set-based; polymorphic declared
	 * types are rejected to avoid discarding subtype data.
	 * 
	 * @param dialect     configured HiRDB dialect
	 * @param source      caller-owned consistent source connection
	 * @param destination separate idle auto-commit connection
	 * @param sourceTable complete source model
	 * @param targetTable complete distinct destination model with a scalar PK
	 * @param types       canonical UDTs including nested and parent dependencies
	 * @return committed copy counts
	 * @throws SQLException on read, bind, verification or transaction failure
	 */
	public static Result copy(HiRDB dialect, Connection source, Connection destination, Table sourceTable,
			Table targetTable, Collection<Type> types) throws SQLException {
		Objects.requireNonNull(dialect);
		Objects.requireNonNull(types);
		if (source == destination || !destination.getAutoCommit())
			throw new IllegalArgumentException("UDT copy owns an idle, separate auto-commit destination connection");
		if (sourceTable.getSchemaName() == null || targetTable.getSchemaName() == null
				|| Objects.equals(sourceTable.getSchemaName(), targetTable.getSchemaName())
						&& Objects.equals(sourceTable.getName(), targetTable.getName()))
			throw new IllegalArgumentException(
					"UDT copy requires explicit, distinct source and destination table identities");
		if (sourceTable.getTableType() == Table.TableType.Temporary
				|| targetTable.getTableType() == Table.TableType.Temporary
				|| "Y".equals(targetTable.getSpecifics().get("hirdb.INSERT_ONLY"))
				|| "Y".equals(targetTable.getSpecifics().get("hirdb.WITHOUT_ROLLBACK")))
			throw new UnsupportedOperationException(
					"UDT copy requires a transactional permanent destination without triggers/INSERT ONLY");
		try (var check = destination.prepareStatement(
				"SELECT N_TRIGGER,INSERT_ONLY,WITHOUT_ROLLBACK FROM MASTER.SQL_TABLES WHERE TABLE_SCHEMA=? AND TABLE_NAME=?")) {
			check.setString(1, targetTable.getSchemaName());
			check.setString(2, targetTable.getName());
			try (var rs = check.executeQuery()) {
				if (!rs.next())
					throw new IllegalArgumentException("Destination table not found");
				if (rs.getInt(1) != 0 || "Y".equals(rs.getString(2)) || "Y".equals(rs.getString(3)))
					throw new UnsupportedOperationException(
							"Actual destination must be transactional without triggers or INSERT ONLY");
			}
		}
		Map<List<String>, Type> registry = new HashMap<>();
		for (var type : types)
			if (registry.putIfAbsent(Arrays.asList(type.getSchemaName(), type.getName()), type) != null)
				throw new IllegalArgumentException("Duplicate UDT identity");
		List<Node> roots = new ArrayList<>(), all = new ArrayList<>();
		if (sourceTable.getColumns().size() != targetTable.getColumns().size())
			throw new IllegalArgumentException("UDT copy requires matching canonical column sets");
		for (var column : targetTable.getColumns()) {
			var original = sourceTable.getColumns().get(column.getName());
			if (original == null || !sameType(original, column))
				throw new IllegalArgumentException("UDT copy requires matching column types: " + column.getName());
			roots.add(node(dialect, column, dialect.createSqlBuilder().name(column.getName()).toString(), null,
					registry, all, new HashSet<>()));
		}
		if (all.stream().noneMatch(Node::udt))
			throw new IllegalArgumentException("Use ordinary JDBC transfer for tables without UDT columns");
		var keys = targetTable.getConstraints().getUniqueConstraints().stream().filter(UniqueConstraint::isPrimaryKey)
				.toList();
		if (keys.size() != 1 || keys.getFirst().getColumns().isEmpty())
			throw new IllegalArgumentException("UDT copy requires one modeled scalar primary key");
		List<Node> keyNodes = new ArrayList<>();
		for (var ref : keys.getFirst().getColumns()) {
			var key = roots.stream().filter(n -> n.column.getName().equals(ref.getName())).findFirst().orElseThrow();
			if (key.udt() || !key.column.isNotNull() || key.column.getArrayDimension() != 0)
				throw new IllegalArgumentException("UDT key must be a non-null scalar");
			keyNodes.add(key);
		}
		// Guard against polymorphic values, including subtypes not present in the
		// supplied model.
		Set<List<String>> used = new HashSet<>();
		for (var n : all)
			if (n.udt())
				used.add(List.of(n.type.getSchemaName(), n.type.getName()));
		for (var connection : List.of(source, destination))
			try (var st = connection.createStatement();
					var rs = st.executeQuery(
							"SELECT SOURCE_SCHEMA,SOURCE_NAME FROM MASTER.SQL_DATATYPES WHERE SOURCE_NAME IS NOT NULL")) {
				while (rs.next())
					if (used.contains(List.of(rs.getString(1).trim(), rs.getString(2).trim())))
						throw new UnsupportedOperationException(
								"UDT copy rejects a declared type with subtypes; use an explicit discriminator-aware transfer");
			}
		String sourceName = dialect.createSqlBuilder().name(sourceTable, true).toString(),
				targetName = dialect.createSqlBuilder().name(targetTable, true).toString();
		var select = new StringJoiner(",");
		for (var n : all)
			select.add(n.udt() ? "CASE WHEN " + n.path + " IS NULL THEN 1 ELSE 0 END"
					: handler(dialect, n.column).readExpression(n.path, n.column));
		String where = String.join(" AND ", keyNodes.stream().map(n -> n.path + "=?").toList());
		var statements = new LinkedHashMap<String, PreparedStatement>();
		long before = count(destination, targetName), copied = 0;
		boolean restore = true;
		Throwable failure = null;
		destination.setAutoCommit(false);
		try {
			try (var st = source.createStatement();
					var rs = st.executeQuery("SELECT " + select + " FROM " + sourceName)) {
				while (rs.next()) {
					Object[] row = new Object[all.size()];
					for (var n : all)
						row[n.position] = n.udt() ? rs.getInt(n.position + 1) == 1
								: n.column.getDataType() == DataType.BLOB ? rs.getBytes(n.position + 1)
										: handler(dialect, n.column).getObject(rs, n.position + 1, n.column);
					for (var key : keyNodes)
						if (row[key.position] == null)
							throw new SQLException("NULL source primary key");
					var values = new StringJoiner(",");
					var columns = new StringJoiner(",");
					for (var n : roots) {
						columns.add(n.path);
						values.add(n.udt() ? Boolean.TRUE.equals(row[n.position]) ? "NULL" : n.constructor
								: handler(dialect, n.column).writeExpression("?", n.column));
					}
					var insert = statement(destination, statements,
							"INSERT INTO " + targetName + " (" + columns + ") VALUES(" + values + ")");
					int parameter = 1;
					for (var n : roots)
						if (!n.udt())
							bind(dialect, insert, parameter++, row[n.position], n.column);
					if (insert.executeUpdate() != 1)
						throw new SQLException("UDT insert affected an unexpected row count");
					for (var n : all)
						if (n.udt() && n.parent != null && n.active(row)) {
							var update = statement(destination, statements,
									"UPDATE " + targetName + " SET " + n.path + "="
											+ (Boolean.TRUE.equals(row[n.position]) ? "NULL" : n.constructor)
											+ " WHERE " + where);
							bindKeys(dialect, update, 1, keyNodes, row);
							if (update.executeUpdate() != 1)
								throw new SQLException("UDT constructor update did not identify one row");
						}
					var leaves = all.stream().filter(n -> !n.udt() && n.parent != null && n.active(row)).toList();
					if (!leaves.isEmpty()) {
						var assignments = new StringJoiner(",");
						for (var n : leaves)
							assignments.add(n.path + "=" + handler(dialect, n.column).writeExpression("?", n.column));
						var update = statement(destination, statements,
								"UPDATE " + targetName + " SET " + assignments + " WHERE " + where);
						parameter = 1;
						for (var n : leaves)
							bind(dialect, update, parameter++, row[n.position], n.column);
						bindKeys(dialect, update, parameter, keyNodes, row);
						if (update.executeUpdate() != 1)
							throw new SQLException("UDT attribute update did not identify one row");
					}
					copied++;
				}
			}
			long after = count(destination, targetName);
			if (after - before != copied)
				throw new SQLException(
						"UDT destination row count changed unexpectedly; exclusive ownership is required");
			destination.commit();
			return new Result(copied, before, after);
		} catch (SQLException | RuntimeException | Error e) {
			failure = e;
			try {
				destination.rollback();
			} catch (SQLException rollback) {
				restore = false;
				e.addSuppressed(rollback);
			}
			throw e;
		} finally {
			SQLException closeFailure = null;
			for (var st : statements.values())
				try {
					st.close();
				} catch (SQLException e) {
					if (closeFailure == null)
						closeFailure = e;
					else
						closeFailure.addSuppressed(e);
				}
			if (restore)
				try {
					destination.setAutoCommit(true);
				} catch (SQLException e) {
					if (closeFailure == null)
						closeFailure = e;
					else
						closeFailure.addSuppressed(e);
				}
			if (closeFailure != null) {
				if (failure != null)
					failure.addSuppressed(closeFailure);
				else
					throw closeFailure;
			}
		}
	}

	private static boolean sameType(Column a, Column b) {
		return a.getDataType() == b.getDataType() && Objects.equals(a.getDataTypeName(), b.getDataTypeName())
				&& Objects.equals(a.getLength(), b.getLength()) && Objects.equals(a.getScale(), b.getScale())
				&& a.getArrayDimension() == b.getArrayDimension()
				&& Objects.equals(a.getSpecifics().get("hirdb.UDT_OWNER"), b.getSpecifics().get("hirdb.UDT_OWNER"))
				&& Objects.equals(a.getSpecifics().get("hirdb.UDT_NAME"), b.getSpecifics().get("hirdb.UDT_NAME"));
	}

	private static Node node(HiRDB dialect, Column column, String path, Node parent, Map<List<String>, Type> registry,
			List<Node> all, Set<List<String>> active) {
		var n = new Node();
		n.column = column.clone();
		n.path = path;
		n.parent = parent;
		n.position = all.size();
		all.add(n);
		if (column.getArrayDimension() != 0)
			throw new UnsupportedOperationException("UDT transfer currently requires scalar columns and attributes");
		String typeName = column.getSpecifics().get("hirdb.UDT_NAME");
		if (typeName == null) {
			handler(dialect, column);
			return n;
		}
		var identity = Arrays.asList(column.getSpecifics().get("hirdb.UDT_OWNER"), typeName);
		n.type = registry.get(identity);
		if (n.type == null || !active.add(identity))
			throw new IllegalArgumentException("Missing or recursive canonical UDT: " + identity);
		if (!"PUBLIC".equals(n.type.getSpecifics().get("hirdb.CONSTRUCTOR_VISIBILITY")))
			throw new UnsupportedOperationException("UDT transfer needs a PUBLIC constructor: " + identity);
		n.constructor = dialect.createSqlBuilder().name(n.type, true)._add("()").toString();
		for (var attr : attributes(n.type, registry, new HashSet<>()).values()) {
			if (!"PUBLIC".equals(attr.getSpecifics().get("hirdb.ENCAPSULATION_LEVEL")))
				throw new UnsupportedOperationException("UDT transfer needs PUBLIC attributes: " + attr.getName());
			n.children.add(node(dialect, attr, path + ".." + dialect.createSqlBuilder().name(attr.getName()), n,
					registry, all, active));
		}
		active.remove(identity);
		return n;
	}

	private static LinkedHashMap<String, Column> attributes(Type type, Map<List<String>, Type> registry,
			Set<Type> active) {
		if (!active.add(type))
			throw new IllegalArgumentException("Cyclic type inheritance");
		var result = new LinkedHashMap<String, Column>();
		String parent = type.getSpecifics().get("hirdb.SOURCE_NAME");
		if (parent != null) {
			var base = registry.get(Arrays.asList(type.getSpecifics().get("hirdb.SOURCE_SCHEMA"), parent));
			if (base == null)
				throw new IllegalArgumentException("Missing parent UDT");
			result.putAll(attributes(base, registry, active));
		}
		for (var attribute : type.getColumns()) {
			var c = new Column(attribute.getName()).setDataType(attribute.getDataType())
					.setDataTypeName(attribute.getDataTypeName()).setLength(attribute.getLength())
					.setScale(attribute.getScale());
			c.getSpecifics().putAll(attribute.getSpecifics());
			if (result.putIfAbsent(c.getName(), c) != null)
				throw new IllegalArgumentException("Duplicate inherited UDT attribute: " + c.getName());
		}
		active.remove(type);
		return result;
	}

	private static com.sqlapp.data.db.datatype.JdbcTypeHandler handler(HiRDB dialect, Column column) {
		var type = dialect.getDbDataTypes().getDbType(column.getDataType());
		if (type == null || Set.of(DataType.OTHER, DataType.STRUCT).contains(column.getDataType()))
			throw new UnsupportedOperationException("No scalar UDT attribute handler: " + column.getName());
		return type.getJdbcTypeHandler();
	}

	private static void bind(HiRDB dialect, PreparedStatement ps, int index, Object value, Column column)
			throws SQLException {
		if (column.getDataType() == DataType.BLOB) {
			if (value == null)
				ps.setNull(index, Types.BLOB);
			else
				ps.setBytes(index, (byte[]) value);
		} else
			handler(dialect, column).setObject(ps, index, value, column);
	}

	private static void bindKeys(HiRDB dialect, PreparedStatement ps, int start, List<Node> keys, Object[] row)
			throws SQLException {
		for (var key : keys)
			bind(dialect, ps, start++, row[key.position], key.column);
	}

	private static long count(Connection c, String name) throws SQLException {
		try (var st = c.createStatement(); var rs = st.executeQuery("SELECT COUNT(*) FROM " + name)) {
			if (!rs.next())
				throw new SQLException("No row count");
			return rs.getLong(1);
		}
	}

	private static PreparedStatement statement(Connection c, LinkedHashMap<String, PreparedStatement> cache, String sql)
			throws SQLException {
		var old = cache.get(sql);
		if (old != null)
			return old;
		if (cache.size() >= 16) {
			var first = cache.entrySet().iterator();
			var entry = first.next();
			entry.getValue().close();
			first.remove();
		}
		var created = c.prepareStatement(sql);
		cache.put(sql, created);
		return created;
	}
}
