/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.oracle.sql;

import java.util.ArrayList;
import java.util.List;

import com.sqlapp.data.db.sql.AlterCatalogFactory;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.schemas.Catalog;
import com.sqlapp.data.schemas.DbObjectDifference;

/**
 * Oracle catalog diff factory that maps partition membership changes across all
 * schemas to {@code EXCHANGE PARTITION}.
 */
public class OracleAlterCatalogFactory extends AlterCatalogFactory {

	@Override
	public List<SqlOperation> createDiffSql(DbObjectDifference difference) {
		Catalog original = difference.getOriginal(Catalog.class);
		Catalog target = difference.getTarget(Catalog.class);
		OraclePartitionChanges.Resolution partitions = OraclePartitionChanges.resolve(difference,
				OraclePartitionChanges.find(original, target), getDialect(), getOptions().isDecorateSchemaName());
		if (!partitions.handled()) {
			return super.createDiffSql(difference);
		}
		Catalog clonedOriginal = original.clone();
		Catalog clonedTarget = target.clone();
		clonedOriginal.setDialect(getDialect());
		clonedTarget.setDialect(getDialect());
		OraclePartitionChanges.keepOriginal(clonedOriginal, clonedTarget);
		List<SqlOperation> result = new ArrayList<>(
				super.createDiffSql(OraclePartitionChanges.diff(clonedOriginal, clonedTarget, difference)));
		result.addAll(0, partitions.first());
		result.addAll(partitions.last());
		return result;
	}
}
