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

import java.util.HashSet;
import com.sqlapp.data.db.dialect.hirdb.HiRDB;
import com.sqlapp.data.schemas.CascadeRule;
import com.sqlapp.data.schemas.Constraint;
import com.sqlapp.data.schemas.ForeignKeyConstraint;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.util.AbstractSqlBuilder;

/** Shared validation and HiRDB-specific constraint syntax. */
final class HiRDBConstraintSupport {
	private HiRDBConstraintSupport() {
	}

	static void validate(Constraint constraint) {
		if (!constraint.isEnable() || Boolean.FALSE.equals(constraint.getEnforced())
				|| constraint.getDeferrability() != null)
			throw new UnsupportedOperationException(
					"HiRDB disabled, non-enforced or deferrable constraint is not supported: " + constraint.getName());
		if ("C".equals(constraint.getSpecifics().get("hirdb.CHECK_PEND"))
				|| "C".equals(constraint.getSpecifics().get("hirdb.CHECK_PEND2")))
			throw new UnsupportedOperationException(
					"Cannot recreate HiRDB check-pending constraint as a validated constraint: "
							+ constraint.getName());
		if (constraint.getName() != null && constraint.getName().isBlank())
			throw new IllegalArgumentException("HiRDB constraint name must not be blank");
	}

	static void name(Constraint constraint, HiRDB dialect, AbstractSqlBuilder<?> builder, boolean leading) {
		if (constraint.getName() != null
				&& (dialect.getConstraintNamePosition() == HiRDB.ConstraintNamePosition.LEADING) == leading)
			builder._add(" CONSTRAINT ").name(constraint.getName()).space();
	}

	static Table referencedPrimaryKey(ForeignKeyConstraint key) {
		validate(key);
		if (key.getMatchOption() != null)
			throw new UnsupportedOperationException("HiRDB MATCH options are not generated: " + key.getName());
		if (key.getRelatedTableCatalogName() != null
				&& !java.util.Objects.equals(key.getCatalogName(), key.getRelatedTableCatalogName()))
			throw new UnsupportedOperationException(
					"HiRDB cross-catalog foreign keys are not supported: " + key.getName());
		Table target = key.getRelatedTable();
		if (target == null || !java.util.Objects.equals(target.getName(), key.getRelatedTableName())
				|| !java.util.Objects.equals(target.getSchemaName(), key.getRelatedTableSchemaName())
				|| target.getConstraints().getPrimaryKeyConstraint() == null)
			throw new IllegalArgumentException(
					"HiRDB REFERENCES requires the referenced table and its primary key in the Schema model: "
							+ key.getName());
		var primary = target.getConstraints().getPrimaryKeyConstraint().getColumns();
		if (key.getColumns().isEmpty() || key.getColumns().size() != primary.size())
			throw new IllegalArgumentException(
					"HiRDB foreign key must match the entire referenced primary key: " + key.getName());
		if (!key.getRelatedColumns().isEmpty()) {
			if (key.getRelatedColumns().size() != primary.size())
				throw new IllegalArgumentException(
						"HiRDB referenced column count differs from primary key: " + key.getName());
			for (int i = 0; i < primary.size(); i++)
				if (!primary.get(i).getName().equals(key.getRelatedColumns().get(i).getName()))
					throw new IllegalArgumentException(
							"HiRDB REFERENCES cannot select or reorder referenced columns: " + key.getName());
		}
		var names = new HashSet<String>();
		for (var column : key.getColumns()) {
			if (!names.add(column.getName()) || key.getTable() == null
					|| !key.getTable().getColumns().contains(column.getName()))
				throw new IllegalArgumentException("Invalid HiRDB foreign key column: " + column.getName());
		}
		return target;
	}

	static void rule(String operation, CascadeRule rule, AbstractSqlBuilder<?> builder) {
		if (rule == null || rule == CascadeRule.None)
			return;
		if (rule != CascadeRule.Cascade && rule != CascadeRule.Restrict)
			throw new UnsupportedOperationException(
					"HiRDB referential actions accept only CASCADE or RESTRICT: " + rule);
		builder._add(" ON ")._add(operation)._add(rule == CascadeRule.Cascade ? " CASCADE" : " RESTRICT");
	}
}
