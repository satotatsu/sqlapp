/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.mysql.partition;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import com.sqlapp.data.db.partition.ExistingPartition;
import com.sqlapp.data.db.partition.IdentifierLimit;
import com.sqlapp.data.db.partition.PartitionBound;
import com.sqlapp.data.db.partition.PartitionBoundValue;
import com.sqlapp.data.db.partition.PartitionEnvironment;
import com.sqlapp.data.db.partition.PartitionInspector;
import com.sqlapp.data.db.partition.PartitionKey;
import com.sqlapp.data.schemas.Partition;
import com.sqlapp.data.schemas.Partitioning;
import com.sqlapp.data.schemas.Table;

/**
 * Reads the RANGE partitions of a MySQL table from its partitioning. A
 * partition has only an upper bound ({@code VALUES LESS THAN}); its lower bound
 * is the upper bound of the partition before it, and the lowest partition has
 * none ({@code MINVALUE}). Bounds are given as dates, converted from the values
 * that the key stores. See {@code docs/development/partition-mysql.md}.
 */
public class MySqlPartitionInspector implements PartitionInspector {

	/** MySQL identifiers, partition names included, have at most 64 characters. */
	public static final int MAX_IDENTIFIER_CHARACTERS = 64;

	@Override
	public List<ExistingPartition> partitionsOf(Table parent, Collection<Table> tables) {
		Partitioning partitioning = parent.getPartitioning();
		List<ExistingPartition> result = new ArrayList<>();
		if (partitioning == null) {
			return result;
		}
		MySqlPartitionKeys.Key key;
		try {
			key = MySqlPartitionKeys.recognize(parent);
		} catch (PartitionKey.UnsupportedKeyException e) {
			key = null;
		}
		// a table with the name of a partition is the table of a detach that did not
		// finish
		java.util.Set<String> names = new java.util.HashSet<>();
		for (Table table : tables) {
			if (java.util.Objects.equals(table.getSchemaName(), parent.getSchemaName())) {
				names.add(table.getName());
			}
		}
		PartitionBoundValue lower = PartitionBoundValue.minValue();
		for (Partition partition : partitioning.getPartitions()) {
			boolean pending = names.contains(partition.getName());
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
				// the bound before could not be read, so this lower bound is not known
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
				IdentifierLimit.characters(MAX_IDENTIFIER_CHARACTERS));
	}
}
