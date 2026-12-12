/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.sql;

import java.util.ArrayList;
import java.util.List;

import com.sqlapp.data.schemas.DbObjectDifference;
import com.sqlapp.data.schemas.State;
import com.sqlapp.util.AbstractSqlBuilder;

/**
 * Replaces a changed trigger, view, function or procedure where the product has
 * no ALTER for it: the original is dropped and the changed one is created. Such
 * changes produced no SQL before, so the target kept the old definition.
 * Privileges granted on a dropped object are not restored by the CREATE.
 */
public class ReplaceDefinitionSqlFactory extends AbstractSqlFactory<Object, AbstractSqlBuilder<?>> {

	@Override
	public List<SqlOperation> createSql(final Object obj) {
		return getSqlFactoryRegistry().createSql(obj, SqlType.CREATE);
	}

	@Override
	public List<SqlOperation> createDiffSql(final DbObjectDifference difference) {
		if (difference.getState() == State.Added) {
			return getSqlFactoryRegistry().createSql(difference.getTarget(), SqlType.CREATE);
		}
		if (difference.getState() == State.Deleted) {
			return getSqlFactoryRegistry().createSql(difference.getOriginal(), SqlType.DROP);
		}
		if (difference.getOriginal() == null || difference.getTarget() == null) {
			return List.of();
		}
		return replace(difference.getOriginal(), difference.getTarget());
	}

	/**
	 * The SQL that replaces {@code original} with {@code target}: DROP, then
	 * CREATE.
	 */
	protected List<SqlOperation> replace(final Object original, final Object target) {
		final List<SqlOperation> result = new ArrayList<>();
		result.addAll(getSqlFactoryRegistry().createSql(original, SqlType.DROP));
		result.addAll(getSqlFactoryRegistry().createSql(target, SqlType.CREATE));
		return result;
	}
}
