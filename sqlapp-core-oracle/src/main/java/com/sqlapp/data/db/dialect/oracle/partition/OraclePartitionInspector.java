/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.oracle.partition;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

import com.sqlapp.data.db.partition.ExistingPartition;
import com.sqlapp.data.db.partition.IdentifierLimit;
import com.sqlapp.data.db.partition.PartitionBound;
import com.sqlapp.data.db.partition.PartitionBoundValue;
import com.sqlapp.data.db.partition.PartitionEnvironment;
import com.sqlapp.data.db.partition.PartitionInspector;
import com.sqlapp.data.db.partition.PartitionKey;
import com.sqlapp.data.db.partition.PartitionPlanIssue;
import com.sqlapp.data.schemas.Partition;
import com.sqlapp.data.schemas.Partitioning;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.util.CommonUtils;

/**
 * Reads the {@code RANGE} partitions of an Oracle table from its partitioning.
 * Each partition has an upper bound ({@code VALUES LESS THAN}); its lower bound
 * is the upper bound of the preceding partition, and the lowest partition has
 * {@code MINVALUE}.
 */
public class OraclePartitionInspector implements PartitionInspector {

	/** Oracle 12.2+ / 18c+ identifiers are limited to 128 bytes. */
	public static final int MAX_IDENTIFIER_BYTES = 128;

	@Override
	public List<PartitionPlanIssue> validateTable(Table parent, Collection<Table> tables) {
		Partitioning partitioning = parent.getPartitioning();
		if (partitioning == null) {
			return List.of();
		}
		List<PartitionPlanIssue> issues = new ArrayList<>();
		if (partitioning.getSubPartitioningType() != null) {
			issues.add(new PartitionPlanIssue(PartitionPlanIssue.Severity.ERROR,
					PartitionPlanIssue.Code.UNSUPPORTED_OPERATION, null, null,
					"Oracle partition maintenance does not support composite partitioning"));
		}
		if (!CommonUtils.isEmpty(partitioning.getSpecifics().get("INTERVAL"))
				|| !CommonUtils.isEmpty(partitioning.getSpecifics().get("oracle.partition.interval"))) {
			issues.add(new PartitionPlanIssue(PartitionPlanIssue.Severity.ERROR,
					PartitionPlanIssue.Code.UNSUPPORTED_OPERATION, null, null,
					"Oracle interval-partitioned tables are managed by the database and not by partition maintenance"));
		}
		if (parent.isCompression()) {
			issues.add(new PartitionPlanIssue(PartitionPlanIssue.Severity.ERROR,
					PartitionPlanIssue.Code.UNSUPPORTED_OPERATION, null, null,
					"Oracle partition maintenance does not support table-level compressed partitioned tables"));
		}
		return issues;
	}

	@Override
	public List<ExistingPartition> partitionsOf(Table parent, Collection<Table> tables) {
		Partitioning partitioning = parent.getPartitioning();
		List<ExistingPartition> result = new ArrayList<>();
		if (partitioning == null) {
			return result;
		}
		OraclePartitionKeys.Key key;
		try {
			key = OraclePartitionKeys.recognize(parent);
		} catch (PartitionKey.UnsupportedKeyException e) {
			key = null;
		}
		// A standalone table with the same name as a partition indicates an interrupted
		// detach.
		Set<String> tableNames = new HashSet<>();
		if (tables != null) {
			for (Table table : tables) {
				if (Objects.equals(normalizeSchema(table.getSchemaName()), normalizeSchema(parent.getSchemaName()))
						&& table.getName() != null) {
					tableNames.add(table.getName().toUpperCase(Locale.ROOT));
				}
			}
		}
		PartitionBoundValue lower = PartitionBoundValue.minValue();
		for (Partition partition : partitioning.getPartitions()) {
			boolean pending = partition.getName() != null
					&& tableNames.contains(partition.getName().toUpperCase(Locale.ROOT));
			String description = partition.getHighValue();
			if (key == null || description == null) {
				result.add(new ExistingPartition(parent.getSchemaName(), partition.getName(),
						PartitionBound.unknown(description)));
				continue;
			}
			PartitionBoundValue upper;
			if ("MAXVALUE".equalsIgnoreCase(description.trim())) {
				upper = PartitionBoundValue.maxValue();
			} else {
				try {
					upper = PartitionBoundValue.of(key.toLiteral(description));
				} catch (IllegalArgumentException e) {
					result.add(new ExistingPartition(parent.getSchemaName(), partition.getName(),
							PartitionBound.unknown(description)));
					lower = null;
					continue;
				}
			}
			if (lower == null) {
				result.add(new ExistingPartition(parent.getSchemaName(), partition.getName(),
						PartitionBound.unknown(description)));
			} else {
				result.add(new ExistingPartition(parent.getSchemaName(), partition.getName(),
						PartitionBound.range(List.of(lower), List.of(upper), "VALUES LESS THAN (" + description + ")"),
						ExistingPartition.Kind.TABLE, pending));
			}
			lower = upper;
		}
		return result;
	}

	@Override
	public PartitionEnvironment observe(Connection connection) throws SQLException {
		DatabaseMetaData metaData = connection.getMetaData();
		return new PartitionEnvironment(metaData.getDatabaseProductName(), metaData.getDatabaseProductVersion(),
				IdentifierLimit.bytes(MAX_IDENTIFIER_BYTES, StandardCharsets.UTF_8));
	}

	private static String normalizeSchema(String schemaName) {
		return schemaName == null ? null : schemaName.toUpperCase(Locale.ROOT);
	}
}
