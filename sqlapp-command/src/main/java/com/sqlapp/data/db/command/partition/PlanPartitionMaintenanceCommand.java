package com.sqlapp.data.db.command.partition;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.sqlapp.data.db.command.AbstractDataSourceCommand;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.metadata.SchemaReader;
import com.sqlapp.data.db.metadata.TableReader;
import com.sqlapp.data.db.partition.PartitionEnvironment;
import com.sqlapp.data.db.partition.PartitionInspector;
import com.sqlapp.data.db.partition.PartitionMaintenance;
import com.sqlapp.data.db.partition.PartitionMaintenanceResult;
import com.sqlapp.data.db.partition.PartitionPlanOptions;
import com.sqlapp.data.db.partition.PartitionPlanReport;
import com.sqlapp.data.db.partition.PartitionPolicy;
import com.sqlapp.data.db.partition.PartitionPolicyResult;
import com.sqlapp.data.parameter.ParametersContext;
import com.sqlapp.data.parameter.ParametersContextBuilder;
import com.sqlapp.data.schemas.Catalog;
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.exceptions.CommandException;
import com.sqlapp.jdbc.sql.SqlComparisonOperator;
import com.sqlapp.util.CommonUtils;
import com.sqlapp.util.DoubleKeyMap;

import lombok.Getter;
import lombok.Setter;

/**
 * Plans partition maintenance from a policy file. It reads the database and
 * applies nothing.
 * <p>
 * The plan is written as JSON to {@link #getOutputFile()} when it is set, and
 * as text to the console. When a policy is UNSUPPORTED or VALIDATION_FAILED the
 * command fails after writing the plan, unless {@link #isFailOnProblems()} is
 * {@code false}.
 * </p>
 */
@Getter
@Setter
public class PlanPartitionMaintenanceCommand extends AbstractDataSourceCommand {

	/** YAML policy file. */
	private File policyFile;
	/** JSON plan to write, or {@code null}. */
	private File outputFile;
	/** Time to plan for, or {@code null} for the current time. */
	private Instant baseTime;
	/** Fails when a policy is UNSUPPORTED or VALIDATION_FAILED. */
	private boolean failOnProblems = true;

	private PartitionMaintenanceResult result;

	@Override
	protected void doRun() {
		if (policyFile == null) {
			throw new CommandException("policyFile is required");
		}
		final List<PartitionPolicy> policies = PartitionPolicyFile.read(policyFile);
		executeNoTran(getDataSource(), connection -> {
			final Dialect dialect = this.getDialect(connection);
			final PartitionInspector inspector = dialect.createPartitionInspector();
			final PartitionEnvironment environment = inspector != null ? inspector.observe(connection)
					: observe(connection);
			final Catalog catalog = readCatalog(connection, dialect, policies);
			this.result = PartitionMaintenance.plan(catalog, policies,
					new PartitionPlanOptions(dialect, environment, baseTime));
		});
		if (outputFile != null) {
			write(outputFile, PartitionPlanReport.toJson(result));
		}
		info(PartitionPlanReport.toText(result));
		if (failOnProblems && !result.isSuccessful()) {
			final Map<PartitionPolicyResult.Status, Integer> summary = result.summary();
			throw new CommandException("Partition maintenance plan has problems: unsupported "
					+ summary.get(PartitionPolicyResult.Status.UNSUPPORTED) + ", validation failed "
					+ summary.get(PartitionPolicyResult.Status.VALIDATION_FAILED));
		}
	}

	private static PartitionEnvironment observe(Connection connection) throws SQLException {
		final DatabaseMetaData metaData = connection.getMetaData();
		return new PartitionEnvironment(metaData.getDatabaseProductName(), metaData.getDatabaseProductVersion(), null);
	}

	/**
	 * Reads the tables to plan with. The table list is read from every schema,
	 * without details, in one read: partitions can be in another schema than
	 * their parent, and a partition that is missed would be planned again. Only
	 * the tables of the policies are read with their columns and constraints.
	 */
	protected Catalog readCatalog(final Connection connection, final Dialect dialect,
			final List<PartitionPolicy> policies) {
		final SchemaReader schemaReader = dialect.getCatalogReader().getSchemaReader();
		final Catalog catalog = new Catalog();
		catalog.setDialect(dialect);
		final List<String> schemaNames = new ArrayList<>();
		for (final Schema schema : schemaReader.getAll(connection)) {
			catalog.getSchemas().add(schema);
			schemaNames.add(schema.getName());
		}
		if (schemaNames.isEmpty()) {
			return catalog;
		}
		final TableReader tableReader = schemaReader.getTableReader();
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

	private static void write(final File file, final String text) {
		try {
			final File parent = file.getAbsoluteFile().getParentFile();
			if (parent != null) {
				Files.createDirectories(parent.toPath());
			}
			Files.writeString(file.toPath(), text, StandardCharsets.UTF_8);
		} catch (final IOException e) {
			throw new CommandException("Partition maintenance plan cannot be written: " + file, e);
		}
	}
}
