/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.sqlserver.partition;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import com.sqlapp.data.db.partition.ExistingPartition;
import com.sqlapp.data.db.partition.IdentifierLimit;
import com.sqlapp.data.db.partition.PartitionBound;
import com.sqlapp.data.db.partition.PartitionBoundValue;
import com.sqlapp.data.db.partition.PartitionEnvironment;
import com.sqlapp.data.db.partition.PartitionInspector;
import com.sqlapp.data.db.partition.PartitionPlanIssue;
import com.sqlapp.data.db.partition.PartitionPlanIssue.Code;
import com.sqlapp.data.db.partition.PartitionPlanIssue.Severity;
import com.sqlapp.data.schemas.Catalog;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Index;
import com.sqlapp.data.schemas.PartitionFunction;
import com.sqlapp.data.schemas.PartitionScheme;
import com.sqlapp.data.schemas.Partitioning;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.util.CommonUtils;

/**
 * Inspects SQL Server {@code RANGE RIGHT} partitioned tables from their
 * partition scheme and partition function. See
 * {@code docs/development/partition-sqlserver.md}.
 */
public class SqlServerPartitionInspector implements PartitionInspector {

	/** SQL Server {@code sysname} limit is 128 characters. */
	public static final int MAX_IDENTIFIER_CHARACTERS = 128;

	private static final Set<String> SUPPORTED_TYPES = Set.of("date", "datetime", "datetime2", "datetimeoffset");

	@Override
	public List<PartitionPlanIssue> validateTable(Table parent, Collection<Table> tables) {
		List<PartitionPlanIssue> issues = new ArrayList<>();
		Partitioning partitioning = parent.getPartitioning();
		if (partitioning == null || CommonUtils.isEmpty(partitioning.getPartitionSchemeName())) {
			issues.add(error(Code.NOT_RANGE_PARTITIONED,
					"Table is not stored on a SQL Server partition scheme: " + parent.getName()));
			return issues;
		}
		PartitionScheme scheme = resolveScheme(parent);
		if (scheme == null) {
			issues.add(error(Code.UNSUPPORTED_OPERATION,
					"Partition scheme not found in catalog: " + partitioning.getPartitionSchemeName()));
			return issues;
		}
		PartitionFunction function = resolveFunction(parent, scheme);
		if (function == null) {
			issues.add(error(Code.UNSUPPORTED_OPERATION,
					"Partition function not found in catalog: " + scheme.getPartitionFunctionName()));
			return issues;
		}
		if (!function.isBoundaryValueOnRight()) {
			issues.add(error(Code.UNSUPPORTED_OPERATION,
					"SQL Server RANGE LEFT partition functions are not supported (only RANGE RIGHT): "
							+ function.getName()));
			return issues;
		}
		Catalog catalog = catalogOf(parent);
		if (catalog != null) {
			long schemeCount = catalog.getPartitionSchemes().stream()
					.filter(s -> function.getName().equalsIgnoreCase(s.getPartitionFunctionName())).count();
			if (schemeCount > 1) {
				issues.add(error(Code.PARTITION_FUNCTION_SHARED,
						"Partition function " + function.getName() + " is shared by " + schemeCount
								+ " partition schemes; SPLIT/MERGE would affect other objects"));
				return issues;
			}
		}
		long tableCount = tables.stream().filter(t -> t.getPartitioning() != null
				&& scheme.getName().equalsIgnoreCase(t.getPartitioning().getPartitionSchemeName())).count();
		if (tableCount > 1) {
			issues.add(error(Code.PARTITION_FUNCTION_SHARED,
					"Partition scheme " + scheme.getName() + " (function " + function.getName() + ") is shared by "
							+ tableCount + " tables; SPLIT/MERGE would affect other tables"));
			return issues;
		}
		if (partitioning.getPartitioningColumns().size() == 1) {
			var ref = partitioning.getPartitioningColumns().get(0);
			Column col = parent.getColumns().get(ref.getName());
			if (col != null) {
				if (!CommonUtils.isEmpty(col.getFormula())) {
					issues.add(error(Code.UNSUPPORTED_KEY,
							"Computed partition key columns are not supported on SQL Server: " + col.getName()));
				}
				String typeName = col.getDataTypeName();
				if (typeName != null && !SUPPORTED_TYPES.contains(typeName.toLowerCase(Locale.ROOT))) {
					issues.add(error(Code.UNSUPPORTED_KEY,
							"SQL Server partition key type is not supported: " + typeName + " on " + col.getName()));
				}
			}
		}
		return issues;
	}

	@Override
	public List<PartitionPlanIssue> validateExpiry(Table parent, Collection<Table> tables) {
		List<PartitionPlanIssue> issues = new ArrayList<>();
		Partitioning partitioning = parent.getPartitioning();
		if (partitioning == null || CommonUtils.isEmpty(partitioning.getPartitionSchemeName())) {
			return issues;
		}
		String schemeName = partitioning.getPartitionSchemeName();
		for (Index index : parent.getIndexes()) {
			String indexScheme = index.getPartitioning() == null ? null
					: index.getPartitioning().getPartitionSchemeName();
			if (indexScheme == null || !schemeName.equalsIgnoreCase(indexScheme)) {
				issues.add(error(Code.NOT_SWITCHABLE,
						"Index " + index.getName() + " on " + parent.getName()
								+ " is not aligned with partition scheme " + schemeName
								+ "; SWITCH PARTITION is not possible"));
			}
		}
		return issues;
	}

	@Override
	public List<ExistingPartition> partitionsOf(Table parent, Collection<Table> tables) {
		List<ExistingPartition> result = new ArrayList<>();
		PartitionScheme scheme = resolveScheme(parent);
		PartitionFunction function = resolveFunction(parent, scheme);
		if (scheme == null || function == null || !function.isBoundaryValueOnRight()) {
			return result;
		}
		List<String> values = function.getValues();
		if (values.isEmpty()) {
			result.add(new ExistingPartition(parent.getSchemaName(), parent.getName() + "_pmax",
					PartitionBound.range(List.of(PartitionBoundValue.minValue()),
							List.of(PartitionBoundValue.maxValue()), "RANGE RIGHT (no boundaries)")));
			return result;
		}
		PartitionBoundValue lower = PartitionBoundValue.minValue();
		for (int i = 0; i < values.size(); i++) {
			String raw = values.get(i);
			String literal = unquote(raw);
			PartitionBoundValue upper = PartitionBoundValue.of(literal);
			String name = i == 0 ? parent.getName() + "_p1" : stagingName(parent.getName(), lower.literal());
			result.add(new ExistingPartition(parent.getSchemaName(), name, PartitionBound.range(List.of(lower),
					List.of(upper), "PARTITION " + (i + 1) + " RANGE RIGHT (< " + raw + ")")));
			lower = upper;
		}
		result.add(new ExistingPartition(parent.getSchemaName(), parent.getName() + "_pmax",
				PartitionBound.range(List.of(lower), List.of(PartitionBoundValue.maxValue()),
						"PARTITION " + (values.size() + 1) + " RANGE RIGHT (>= " + values.getLast() + ")")));
		return result;
	}

	@Override
	public PartitionEnvironment observe(Connection connection) throws SQLException {
		DatabaseMetaData metaData = connection.getMetaData();
		return new PartitionEnvironment(metaData.getDatabaseProductName(), metaData.getDatabaseProductVersion(),
				IdentifierLimit.characters(MAX_IDENTIFIER_CHARACTERS));
	}

	static Catalog catalogOf(Table parent) {
		return parent == null ? null : parent.getAncestor(Catalog.class);
	}

	static PartitionScheme resolveScheme(Table parent) {
		Catalog catalog = catalogOf(parent);
		if (parent == null || parent.getPartitioning() == null || catalog == null) {
			return null;
		}
		String schemeName = parent.getPartitioning().getPartitionSchemeName();
		if (CommonUtils.isEmpty(schemeName)) {
			return null;
		}
		return catalog.getPartitionSchemes().get(schemeName);
	}

	static PartitionFunction resolveFunction(Table parent, PartitionScheme scheme) {
		Catalog catalog = catalogOf(parent);
		if (parent == null || scheme == null || catalog == null
				|| CommonUtils.isEmpty(scheme.getPartitionFunctionName())) {
			return null;
		}
		return catalog.getPartitionFunctions().get(scheme.getPartitionFunctionName());
	}

	/**
	 * Staging table name {@code 
	 * 
	<table>
	 * _x<boundary>} for a partition starting at {@code lowerLiteral}.
	 */
	static String stagingName(String tableName, String lowerLiteral) {
		String normalized = lowerLiteral == null ? "" : lowerLiteral.replaceFirst("\\.0+(?=$|[+-]|Z)", "");
		String compact = normalized.replaceAll("[^0-9]", "");
		return tableName + "_x" + compact;
	}

	static String unquote(String raw) {
		if (raw == null) {
			return null;
		}
		String trimmed = raw.trim();
		if ((trimmed.startsWith("N'") || trimmed.startsWith("n'")) && trimmed.endsWith("'") && trimmed.length() >= 3) {
			return trimmed.substring(2, trimmed.length() - 1).replace("''", "'");
		}
		if (trimmed.startsWith("'") && trimmed.endsWith("'") && trimmed.length() >= 2) {
			return trimmed.substring(1, trimmed.length() - 1).replace("''", "'");
		}
		return trimmed;
	}

	private static PartitionPlanIssue error(Code code, String message) {
		return new PartitionPlanIssue(Severity.ERROR, code, null, null, message);
	}
}
