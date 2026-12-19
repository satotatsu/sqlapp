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
package com.sqlapp.data.db.dialect.hirdb.sql;

import java.util.*;
import com.sqlapp.data.db.dialect.hirdb.HiRDB;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.*;

/**
 * Reviewable, explicitly phased table replacement. Never executes or drops the
 * backup.
 * 
 * @param prepareSql      staging table definitions
 * @param copySql         reviewed transactional data copy
 * @param verificationSql count queries supplementing full value verification
 * @param cutoverSql      individually reconciled nontransactional renames
 * @param backupTable     qualified identity of the retained original
 * @param prerequisites   mandatory operational and dependency checks
 */
public record HiRDBTableRebuildPlan(List<String> prepareSql, String copySql, List<String> verificationSql,
		List<String> cutoverSql, String backupTable, List<String> prerequisites) {
	/**
	 * Creates immutable phase lists.
	 * 
	 * @param prepareSql      staging table definitions
	 * @param copySql         reviewed transactional data copy
	 * @param verificationSql count queries supplementing full value verification
	 * @param cutoverSql      individually reconciled nontransactional renames
	 * @param backupTable     qualified identity of the retained original
	 * @param prerequisites   mandatory operational and dependency checks
	 */
	public HiRDBTableRebuildPlan {
		prepareSql = List.copyOf(prepareSql);
		verificationSql = List.copyOf(verificationSql);
		cutoverSql = List.copyOf(cutoverSql);
		prerequisites = List.copyOf(prerequisites);
	}

	/**
	 * Plans a replacement with explicit staging/backup names and optional native
	 * copy expressions.
	 * 
	 * @param dialect     owning dialect
	 * @param original    current complete table
	 * @param target      desired complete table
	 * @param stagingName unused staging name
	 * @param backupName  unused retained-backup name
	 * @param expressions reviewed expressions keyed by target column
	 * @return phased plan that never executes automatically
	 */
	public static HiRDBTableRebuildPlan prepare(HiRDB dialect, Table original, Table target, String stagingName,
			String backupName, Map<String, String> expressions) {
		Objects.requireNonNull(expressions);
		if (!Objects.equals(original.getSchemaName(), target.getSchemaName())
				|| !Objects.equals(original.getName(), target.getName()) || original.getSchemaName() == null
				|| stagingName == null || backupName == null || stagingName.isBlank() || backupName.isBlank()
				|| stagingName.equals(backupName) || Set.of(stagingName, backupName).contains(original.getName()))
			throw new IllegalArgumentException(
					"Rebuild requires matching source/target identity and two distinct staging/backup names in that schema");
		for (var table : List.of(original, target)) {
			if (table.getTableType() != null && table.getTableType() != Table.TableType.File
					|| table.getPartitioning() != null || "Y".equals(table.getSpecifics().get("hirdb.INSERT_ONLY"))
					|| "Y".equals(table.getSpecifics().get("hirdb.WITHOUT_ROLLBACK"))
					|| table.getSchema() != null && table.getSchema().getTriggers().stream()
							.anyMatch(t -> Objects.equals(t.getTableName(), table.getName())))
				throw new UnsupportedOperationException(
						"Rebuild requires a permanent, nonpartitioned, transactional table without triggers or INSERT ONLY");
			if (table.getConstraints().stream().anyMatch(c -> !(c instanceof UniqueConstraint)))
				throw new UnsupportedOperationException(
						"Rebuild requires explicit dependency handling for CHECK/FK constraints");
			if (table.getIndexes().stream().anyMatch(i -> i.getIndexType() != IndexType.Clustered))
				throw new UnsupportedOperationException(
						"Rebuild supports inline PK/cluster keys; named standalone indexes require an explicit dependency plan");
			if (table.getColumns().stream()
					.anyMatch(c -> c.getSpecifics().containsKey("hirdb.UDT_NAME") || c.getArrayDimension() != 0
							|| c.getDataType() == com.sqlapp.data.db.datatype.DataType.SQLXML
							|| c.getSpecifics().containsKey("hirdb.RESERVED_COLUMN")))
				throw new UnsupportedOperationException(
						"Rebuild copy requires scalar native columns; use explicit transfer for UDT/XML/arrays/reserved storage");
		}
		for (String key : expressions.keySet())
			if (!target.getColumns().contains(key))
				throw new IllegalArgumentException("Unknown target expression column: " + key);
		var stage = target.clone().setName(stagingName);
		var registry = dialect.createSqlFactoryRegistry();
		var prepare = registry.createSql(stage, SqlType.CREATE).stream().map(op -> op.getSqlText()).toList();
		var names = new StringJoiner(",");
		var select = new StringJoiner(",");
		for (var column : target.getColumns()) {
			names.add(dialect.createSqlBuilder().name(column.getName()).toString());
			String expression = expressions.get(column.getName());
			var old = original.getColumns().get(column.getName());
			if (expression != null) {
				if (expression.isBlank() || expression.indexOf(0) >= 0)
					throw new IllegalArgumentException("Empty copy expression");
			} else if (old == null) {
				if (column.getDefaultValue() != null)
					expression = column.getDefaultValue();
				else if (!column.isNotNull())
					expression = "NULL";
				else
					throw new IllegalArgumentException(
							"New NOT NULL column requires a copy expression/default: " + column.getName());
			} else {
				if (old.getDataType() != column.getDataType() || !Objects.equals(old.getLength(), column.getLength())
						|| !Objects.equals(old.getScale(), column.getScale())
						|| !Objects.equals(old.getCharacterSet(), column.getCharacterSet()))
					throw new IllegalArgumentException(
							"Logical type/length change requires an explicit native copy expression: "
									+ column.getName());
				expression = dialect.createSqlBuilder().name(old.getName()).toString();
			}
			select.add(expression);
		}
		String source = dialect.createSqlBuilder().name(original, true).toString(),
				destination = dialect.createSqlBuilder().name(stage, true).toString();
		String copy = "INSERT INTO " + destination + " (" + names + ") SELECT " + select + " FROM " + source;
		var backup = original.clone().setName(backupName);
		return new HiRDBTableRebuildPlan(prepare, copy,
				List.of("SELECT COUNT(*) FROM " + source, "SELECT COUNT(*) FROM " + destination),
				List.of(dialect.createSqlBuilder()._add("ALTER TABLE ").name(original, true)._add(" RENAME TABLE TO ")
						.name(backupName).toString(),
						dialect.createSqlBuilder()._add("ALTER TABLE ").name(stage, true)._add(" RENAME TABLE TO ")
								.name(original.getName()).toString()),
				dialect.createSqlBuilder().name(backup, true).toString(),
				List.of("Verify staging and backup identities do not exist in a freshly read catalog",
						"Quiesce writers and hold exclusive operational ownership through verification and cutover",
						"Verify no incoming foreign keys, dependent views/routines/triggers, grants or external dependencies; this plan does not retarget them",
						"Copy in a JDBC transaction; rollback copy on any conversion/constraint failure",
						"Verify complete row values and required constraints, not just the two row counts; commit the verified copy before cutover",
						"HiRDB DDL is not transactionally atomic: reconcile each rename before proceeding or reversing it",
						"Retain the backup table; its removal requires a separate, explicitly reviewed operation"));
	}
}
