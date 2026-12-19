/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.mysql.sql;

import java.util.ArrayList;
import java.util.List;

import com.sqlapp.data.db.sql.AlterCatalogFactory;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.schemas.Catalog;
import com.sqlapp.data.schemas.DbObjectDifference;

/**
 * MySQL catalog diff factory that reports unsupported partition membership
 * changes across all schemas before generating table SQL.
 */
public class MySqlAlterCatalogFactory extends AlterCatalogFactory {

	@Override
	public List<SqlOperation> createDiffSql(DbObjectDifference difference) {
		Catalog original = difference.getOriginal(Catalog.class);
		Catalog target = difference.getTarget(Catalog.class);
		MySqlPartitionChanges.Resolution partitions = MySqlPartitionChanges.resolve(difference,
				MySqlPartitionChanges.find(original, target), getDialect());
		if (!partitions.handled()) {
			return super.createDiffSql(difference);
		}
		Catalog clonedOriginal = original.clone();
		Catalog clonedTarget = target.clone();
		clonedOriginal.setDialect(getDialect());
		clonedTarget.setDialect(getDialect());
		MySqlPartitionChanges.keepOriginal(clonedOriginal, clonedTarget);
		List<SqlOperation> result = new ArrayList<>(
				super.createDiffSql(MySqlPartitionChanges.diff(clonedOriginal, clonedTarget, difference)));
		result.addAll(0, partitions.comments());
		return result;
	}
}
