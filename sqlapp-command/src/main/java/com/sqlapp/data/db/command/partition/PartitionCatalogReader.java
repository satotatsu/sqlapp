package com.sqlapp.data.db.command.partition;

import java.sql.Connection;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.metadata.SchemaReader;
import com.sqlapp.data.db.metadata.TableReader;
import com.sqlapp.data.db.partition.PartitionPolicy;
import com.sqlapp.data.parameter.ParametersContext;
import com.sqlapp.data.parameter.ParametersContextBuilder;
import com.sqlapp.data.schemas.Catalog;
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.jdbc.sql.SqlComparisonOperator;
import com.sqlapp.util.CommonUtils;
import com.sqlapp.util.DoubleKeyMap;

/**
 * Reads the tables that partition maintenance plans with.
 */
public final class PartitionCatalogReader {

	private PartitionCatalogReader() {
	}

	/**
	 * Reads the table list of every schema, without details, in one read:
	 * partitions can be in another schema than their parent, and a partition that
	 * is missed would be planned again. Foreign tables are read too, for the same
	 * reason. Only the tables of the policies are read with their columns and
	 * constraints.
	 */
	public static Catalog read(final Connection connection, final Dialect dialect,
			final List<PartitionPolicy> policies) {
		final var catalogReader = dialect.getCatalogReader();
		final SchemaReader schemaReader = catalogReader.getSchemaReader();
		final Catalog catalog = new Catalog();
		catalog.setDialect(dialect);
		if (catalogReader.getPartitionFunctionReader() != null) {
			catalogReader.getPartitionFunctionReader().getAll(connection).forEach(catalog.getPartitionFunctions()::add);
		}
		if (catalogReader.getPartitionSchemeReader() != null) {
			catalogReader.getPartitionSchemeReader().getAll(connection).forEach(catalog.getPartitionSchemes()::add);
		}
		final List<String> schemaNames = new ArrayList<>();
		for (final Schema schema : schemaReader.getAll(connection)) {
			catalog.getSchemas().add(schema);
			schemaNames.add(schema.getName());
		}
		if (schemaNames.isEmpty()) {
			return catalog;
		}
		final TableReader tableReader = schemaReader.getTableReader();
		// a partition can be a foreign table; one that is not read would be planned
		// again
		tableReader.setReadForeignTables(true);
		// a partition with a pending detach is finished or reported, never detached
		// again
		tableReader.setReadDetachPending(true);
		final ParametersContext context = ParametersContextBuilder.create()
				.schemaName(SqlComparisonOperator.IN, schemaNames.toArray(new String[0])).build();
		final List<Table> tables = tableReader.getAll(connection, context);
		final boolean allSchemas = policies.stream().anyMatch(p -> p.schemaName() == null);
		final Set<String> detailSchemas = new LinkedHashSet<>();
		if (allSchemas) {
			detailSchemas.addAll(schemaNames);
		} else {
			policies.forEach(p -> detailSchemas.add(p.schemaName()));
		}
		final Set<String> policyTables = new LinkedHashSet<>();
		policies.forEach(p -> policyTables.add(p.tableName()));
		final ParametersContext detailContext = ParametersContextBuilder.create()
				.schemaName(SqlComparisonOperator.IN, detailSchemas.toArray(new String[0]))
				.tableName(SqlComparisonOperator.IN, policyTables.toArray(new String[0])).build();
		final DoubleKeyMap<String, String, Table> details = CommonUtils.doubleKeyMap();
		tableReader.getAllFull(connection, detailContext).forEach(t -> details.put(t.getSchemaName(), t.getName(), t));
		for (final Table table : tables) {
			final Schema schema = catalog.getSchemas().get(table.getSchemaName());
			if (schema == null) {
				continue;
			}
			final Table detail = details.get(table.getSchemaName(), table.getName());
			schema.getTables().add(detail != null ? detail : table);
		}
		return catalog;
	}
}
