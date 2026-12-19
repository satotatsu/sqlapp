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
 * Reviewable, explicitly phased table replacement. Planning has no side
 * effects; explicit cutover execution never drops the backup.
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
	 * Observed completed nontransactional cutover statements.
	 * 
	 * @param completedSql SQL that completed before return
	 */
	public record CutoverResult(List<String> completedSql) {
		/**
		 * Copies the completed statement trace.
		 * 
		 * @param completedSql completed statements
		 */
		public CutoverResult {
			completedSql = List.copyOf(completedSql);
		}
	}

	/** A partial DDL cutover requires reconciliation, not blind replay. */
	public static final class CutoverException extends java.sql.SQLException {
		private static final long serialVersionUID = 1L;
		private final CutoverResult progress;
		private final String failedSql;

		private CutoverException(CutoverResult progress, String failedSql, java.sql.SQLException cause) {
			super("HiRDB cutover stopped after " + progress.completedSql().size()
					+ " statements; reconcile table identities and retained copies before recovery",
					cause.getSQLState(), cause.getErrorCode(), cause);
			this.progress = progress;
			this.failedSql = failedSql;
		}

		/**
		 * Returns statements observed completed before the failure.
		 * 
		 * @return immutable completed trace
		 */
		public CutoverResult progress() {
			return progress;
		}

		/**
		 * Returns the statement whose completion must be reconciled.
		 * 
		 * @return failed SQL
		 */
		public String failedSql() {
			return failedSql;
		}
	}

	/**
	 * Executes only the reviewed cutover on an idle auto-commit connection. Copy
	 * phases must already be committed and full values verified under quiesced
	 * writers. Fresh row-count equality is an additional guard, not a
	 * value-equivalence guarantee.
	 * 
	 * @param connection idle auto-commit connection exclusively owned during
	 *                   cutover
	 * @return observed completed SQL; stage and backup remain for explicit cleanup
	 * @throws java.sql.SQLException on verification or partial execution failure
	 */
	public CutoverResult executeCutover(java.sql.Connection connection) throws java.sql.SQLException {
		if (!connection.getAutoCommit())
			throw new IllegalArgumentException(
					"Cutover requires an idle auto-commit connection after copy commit and value verification");
		Long expected = null;
		try (var st = connection.createStatement()) {
			for (var sql : verificationSql)
				try (var rs = st.executeQuery(sql)) {
					if (!rs.next())
						throw new java.sql.SQLException("Missing rebuild verification count");
					long count = rs.getLong(1);
					if (rs.wasNull() || rs.next())
						throw new java.sql.SQLException("Invalid rebuild verification count");
					if (expected != null && count != expected)
						throw new java.sql.SQLException(
								"Source, stage and backup counts differ; cutover was not started");
					expected = count;
				}
		}
		var completed = new ArrayList<String>();
		for (var sql : cutoverSql) {
			try (var st = connection.createStatement()) {
				st.execute(sql);
				completed.add(sql);
			} catch (java.sql.SQLException ex) {
				throw new CutoverException(new CutoverResult(completed), sql, ex);
			}
		}
		return new CutoverResult(completed);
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
		var catalog = original.getSchema() == null ? null : original.getSchema().getAncestor(Catalog.class);
		var grants = catalog == null ? List.<ObjectPrivilege>of()
				: catalog.getObjectPrivileges().stream()
						.filter(g -> Objects.equals(g.getSchemaName(), original.getSchemaName())
								&& Objects.equals(g.getObjectName(), original.getName()))
						.toList();
		return prepare(dialect, original, target, stagingName, backupName, expressions,
				new Dependencies(List.of(), grants));
	}

	/**
	 * Explicit complete dependency inventory; views are in creation order.
	 * 
	 * @param views      views that must be detached and recreated, in dependency
	 *                   order
	 * @param privileges table/view grants to restore after cutover
	 */
	public record Dependencies(List<View> views, List<ObjectPrivilege> privileges) {
		/**
		 * Copies the inventory lists.
		 * 
		 * @param views      ordered dependent views
		 * @param privileges explicit grants to restore
		 */
		public Dependencies {
			views = List.copyOf(views);
			privileges = List.copyOf(privileges);
		}
	}

	/**
	 * Plans rebuilding with a reviewed dependency inventory.
	 * 
	 * @param dialect      owning dialect
	 * @param original     current table
	 * @param target       desired table; CHECK/FK staging names are resolved in
	 *                     prepareSql
	 * @param stagingName  new staging table
	 * @param backupName   retained original table
	 * @param expressions  explicit copy expressions
	 * @param dependencies complete ordered views and access grants
	 * @return copy and complete nontransactional cutover phases
	 */
	public static HiRDBTableRebuildPlan prepare(HiRDB dialect, Table original, Table target, String stagingName,
			String backupName, Map<String, String> expressions, Dependencies dependencies) {
		Objects.requireNonNull(dependencies);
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
					|| "Y".equals(table.getSpecifics().get("hirdb.WITHOUT_ROLLBACK")))
				throw new UnsupportedOperationException(
						"Rebuild requires a permanent, nonpartitioned, transactional table without INSERT ONLY");
			if (table.getColumns().stream()
					.anyMatch(c -> c.getSpecifics().containsKey("hirdb.UDT_NAME") || c.getArrayDimension() != 0
							|| c.getDataType() == com.sqlapp.data.db.datatype.DataType.SQLXML
							|| c.getSpecifics().containsKey("hirdb.RESERVED_COLUMN")
							|| "Y".equals(c.getSpecifics().get("hirdb.SYSTEM_GENERATED"))))
				throw new UnsupportedOperationException(
						"Rebuild copy requires scalar native columns; use explicit transfer for UDT/XML/arrays/reserved/generated storage");
		}
		for (String key : expressions.keySet())
			if (!target.getColumns().contains(key))
				throw new IllegalArgumentException("Unknown target expression column: " + key);
		boolean copyCutover = List.of(original, target).stream()
				.anyMatch(t -> t.getConstraints().stream().anyMatch(c -> !(c instanceof UniqueConstraint))
						|| t.getColumns().stream().anyMatch(c -> c.getCheckConstraint() != null));
		// Incoming constraints cannot be rebound by standalone ALTER on V10 10-00.
		if (original.getSchema() != null) {
			var schemas = original.getSchema().getAncestor(Catalog.class) == null ? List.of(original.getSchema())
					: new ArrayList<>(original.getSchema().getAncestor(Catalog.class).getSchemas());
			for (var schema : schemas)
				for (var table : schema.getTables())
					for (var fk : table.getConstraints().getForeignKeyConstraints())
						if (Objects.equals(fk.getRelatedTableSchemaName(), original.getSchemaName())
								&& Objects.equals(fk.getRelatedTableName(), original.getName()))
							throw new UnsupportedOperationException(
									"Incoming/self foreign keys require a coordinated referencing-table rebuild: "
											+ fk.getName());
		}
		var stage = target.clone().setName(stagingName);
		int constraintOrdinal = 0;
		for (var c : stage.getConstraints())
			if (!(c instanceof UniqueConstraint))
				c.setName(stagingName + "_C" + (++constraintOrdinal));
		for (var c : stage.getColumns())
			if (c.getCheckConstraint() != null)
				c.getCheckConstraint().setName(stagingName + "_C" + (++constraintOrdinal));
		stage.getIndexes().removeIf(i -> i.getIndexType() != IndexType.Clustered);
		var stagingIndexes = new ArrayList<Index>();
		int indexOrdinal = 0;
		for (var index : target.getIndexes())
			if (index.getIndexType() != IndexType.Clustered
					&& !com.sqlapp.data.db.sql.AbstractCreateTableFactory.isConstraintIndex(target, index)) {
				var temporary = index.clone().setName(stagingName + "_I" + (++indexOrdinal));
				stage.getIndexes().add(temporary);
				stagingIndexes.add(temporary);
			}

		for (var fk : stage.getConstraints().getForeignKeyConstraints()) {
			var requested = target.getConstraints().getForeignKeyConstraints()
					.get(stage.getConstraints().getForeignKeyConstraints().indexOf(fk));
			var related = requested.getRelatedTable();
			if (related == null || related.getConstraints().getPrimaryKeyConstraint() == null)
				throw new IllegalArgumentException(
						"Rebuild FK requires its referenced primary-key table in the Schema model");
			if (Objects.equals(related.getSchemaName(), original.getSchemaName())
					&& Objects.equals(related.getName(), original.getName()))
				throw new UnsupportedOperationException("Self-referencing rebuild requires a coordinated table graph");
			fk.getRelatedColumns().clear();
			for (var ref : related.getConstraints().getPrimaryKeyConstraint().getColumns())
				fk.getRelatedColumns().add(new ReferenceColumn(related.getColumns().get(ref.getName())));
		}
		var registry = dialect.createSqlFactoryRegistry();
		var prepare = new ArrayList<>(
				registry.createSql(stage, SqlType.CREATE).stream().map(op -> op.getSqlText()).toList());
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
				if (old.getDataType() != column.getDataType()
						|| !Objects.equals(old.getDataTypeName(), column.getDataTypeName())
						|| !Objects.equals(old.getLength(), column.getLength())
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
		if (copyCutover) {
			backup.getIndexes().clear();
			backup.getConstraints().clear();
			for (var c : backup.getColumns())
				c.setCheckConstraint(null);
			prepare.addAll(registry.createSql(backup, SqlType.CREATE).stream().map(op -> op.getSqlText()).toList());
			var backupColumns = new StringJoiner(",");
			for (var c : original.getColumns())
				backupColumns.add(dialect.createSqlBuilder().name(c.getName()).toString());
			prepare.add("INSERT INTO " + dialect.createSqlBuilder().name(backup, true) + " (" + backupColumns
					+ ") SELECT " + backupColumns + " FROM " + source);
		}

		var cutover = new ArrayList<String>();
		var viewKeys = new HashSet<List<String>>();
		for (var view : dependencies.views()) {
			if (view.getSchemaName() == null || !viewKeys.add(List.of(view.getSchemaName(), view.getName())))
				throw new IllegalArgumentException("Views require unique qualified identities in creation order");
			registry.createSql(view, SqlType.CREATE); // Validate complete source before returning any destructive
														// phase.
		}
		var reverseViews = new ArrayList<>(dependencies.views());
		Collections.reverse(reverseViews);
		for (var view : reverseViews)
			cutover.addAll(registry.createSql(view, SqlType.DROP).stream().map(op -> op.getSqlText()).toList());
		var triggers = original.getSchema() == null ? List.<Trigger>of()
				: original.getSchema().getTriggers().stream()
						.filter(t -> Objects.equals(t.getTableName(), original.getName())).toList();
		for (var trigger : triggers) {
			registry.createSql(trigger, SqlType.CREATE);
			cutover.addAll(registry.createSql(trigger, SqlType.DROP).stream().map(op -> op.getSqlText()).toList());
		}
		for (var grant : dependencies.privileges())
			if (Objects.equals(grant.getSchemaName(), original.getSchemaName())
					&& Objects.equals(grant.getObjectName(), original.getName()))
				cutover.addAll(registry.createSql(grant, SqlType.REVOKE).stream().map(op -> op.getSqlText()).toList());
		for (var index : stagingIndexes)
			cutover.addAll(registry.createSql(index, SqlType.DROP).stream().map(op -> op.getSqlText()).toList());
		for (var index : original.getIndexes())
			if (index.getIndexType() != IndexType.Clustered
					&& !com.sqlapp.data.db.sql.AbstractCreateTableFactory.isConstraintIndex(original, index))
				cutover.addAll(registry.createSql(index, SqlType.DROP).stream().map(op -> op.getSqlText()).toList());
		if (copyCutover) {
			cutover.addAll(registry.createSql(original, SqlType.DROP).stream().map(op -> op.getSqlText()).toList());
			var finalTable = target.clone();
			finalTable.getIndexes().removeIf(i -> i.getIndexType() != IndexType.Clustered);
			for (var fk : finalTable.getConstraints().getForeignKeyConstraints()) {
				var requested = target.getConstraints().getForeignKeyConstraints()
						.get(finalTable.getConstraints().getForeignKeyConstraints().indexOf(fk));
				var related = requested.getRelatedTable();
				fk.getRelatedColumns().clear();
				for (var ref : related.getConstraints().getPrimaryKeyConstraint().getColumns())
					fk.getRelatedColumns().add(new ReferenceColumn(related.getColumns().get(ref.getName())));
			}
			cutover.addAll(registry.createSql(finalTable, SqlType.CREATE).stream().map(op -> op.getSqlText()).toList());
			cutover.add("INSERT INTO " + source + " (" + names + ") SELECT " + names + " FROM " + destination);
		} else {
			cutover.add(dialect.createSqlBuilder()._add("ALTER TABLE ").name(original, true)._add(" RENAME TABLE TO ")
					.name(backupName).toString());
			cutover.add(dialect.createSqlBuilder()._add("ALTER TABLE ").name(stage, true)._add(" RENAME TABLE TO ")
					.name(original.getName()).toString());
		}

		for (var index : target.getIndexes())
			if (index.getIndexType() != IndexType.Clustered
					&& !com.sqlapp.data.db.sql.AbstractCreateTableFactory.isConstraintIndex(target, index))
				cutover.addAll(registry.createSql(index, SqlType.CREATE).stream().map(op -> op.getSqlText()).toList());
		for (var view : dependencies.views())
			cutover.addAll(registry.createSql(view, SqlType.CREATE).stream().map(op -> op.getSqlText()).toList());
		for (var trigger : triggers)
			cutover.addAll(registry.createSql(trigger, SqlType.CREATE).stream().map(op -> op.getSqlText()).toList());
		for (var grant : dependencies.privileges()) {
			if (!(Objects.equals(grant.getSchemaName(), original.getSchemaName())
					&& Objects.equals(grant.getObjectName(), original.getName()))
					&& !viewKeys.contains(Arrays.asList(grant.getSchemaName(), grant.getObjectName())))
				throw new IllegalArgumentException(
						"Rebuild grant must target the replaced table or an inventoried view");
			cutover.addAll(registry.createSql(grant, SqlType.GRANT).stream().map(op -> op.getSqlText()).toList());
		}
		return new HiRDBTableRebuildPlan(prepare, copy,
				(copyCutover
						? List.of("SELECT COUNT(*) FROM " + source, "SELECT COUNT(*) FROM " + destination,
								"SELECT COUNT(*) FROM " + dialect.createSqlBuilder().name(backup, true))
						: List.of("SELECT COUNT(*) FROM " + source, "SELECT COUNT(*) FROM " + destination)),
				cutover, dialect.createSqlBuilder().name(backup, true).toString(),
				List.of("Verify staging, backup and generated staging-index identities do not exist in a freshly read catalog",
						"Quiesce writers and hold exclusive operational ownership through verification and cutover",
						"Verify no incoming foreign keys; provide the complete dependent view creation order and grants; audit cross-schema dependencies and routines manually",
						"Copy in a JDBC transaction; rollback copy on any conversion/constraint failure",
						"Verify complete original/stage/backup values and required constraints, not just counts; commit verified copies before cutover. CHECK/FK rebuild uses DROP/CREATE/copy because constrained-table RENAME is unsupported; retain stage and backup until post-cutover verification",
						"Execute cutover only on an idle auto-commit connection (use executeCutover); HiRDB JDBC rejects COMMIT as Statement SQL. DDL is not atomic: reconcile every completed step before recovery",
						"Retain the backup table; its removal requires a separate, explicitly reviewed operation. Named indexes are detached at cutover; reconcile and recreate original dependencies manually if cutover fails"));
	}
}
