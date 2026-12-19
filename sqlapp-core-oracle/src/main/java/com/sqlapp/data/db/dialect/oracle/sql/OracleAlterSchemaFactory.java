/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.oracle.sql;

import java.util.ArrayList;
import java.util.List;

import com.sqlapp.data.db.sql.AlterSchemaFactory;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.schemas.DbObjectDifference;
import com.sqlapp.data.schemas.Schema;

/**
 * Oracle schema diff factory that maps partition membership changes to
 * {@code EXCHANGE PARTITION} around the remaining schema alterations.
 */
public class OracleAlterSchemaFactory extends AlterSchemaFactory {

	@Override
	public List<SqlOperation> createDiffSql(DbObjectDifference difference) {
		Schema original = difference.getOriginal(Schema.class);
		Schema target = difference.getTarget(Schema.class);
		OraclePartitionChanges.Resolution partitions = OraclePartitionChanges.resolve(difference,
				OraclePartitionChanges.find(original, target), getDialect(), getOptions().isDecorateSchemaName());
		if (!partitions.handled()) {
			return super.createDiffSql(difference);
		}
		Schema clonedOriginal = original.clone();
		Schema clonedTarget = target.clone();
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
