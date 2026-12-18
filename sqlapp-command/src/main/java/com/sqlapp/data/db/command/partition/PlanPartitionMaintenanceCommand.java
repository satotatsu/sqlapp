package com.sqlapp.data.db.command.partition;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.sqlapp.data.db.command.AbstractDataSourceCommand;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.partition.DatabaseIdentity;
import com.sqlapp.data.db.partition.DefaultPartitionRows;
import com.sqlapp.data.db.partition.PartitionKey;
import com.sqlapp.data.db.partition.ParentTableIdentity;
import com.sqlapp.data.db.partition.PartitionApplySupport;
import com.sqlapp.data.db.partition.PartitionEnvironment;
import com.sqlapp.data.db.partition.PartitionInspector;
import com.sqlapp.data.db.partition.PartitionMaintenance;
import com.sqlapp.data.db.partition.PartitionMaintenanceResult;
import com.sqlapp.data.db.partition.PartitionPlanOptions;
import com.sqlapp.data.db.partition.PartitionPlanReport;
import com.sqlapp.data.db.partition.PartitionPlanTargets;
import com.sqlapp.data.db.partition.PartitionPolicy;
import com.sqlapp.data.db.partition.PartitionPolicyResult;
import com.sqlapp.data.db.partition.PartitionRetirement;
import com.sqlapp.data.schemas.Catalog;
import com.sqlapp.exceptions.CommandException;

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
	/**
	 * Directory of the apply records, read to plan the archive and drop of detached
	 * tables, or {@code null} for the default of the apply.
	 */
	private File runDirectory;

	/**
	 * Fails when a policy is UNSUPPORTED or VALIDATION_FAILED, or an archive or
	 * drop has an error.
	 */
	private boolean failOnProblems = true;

	private PartitionMaintenanceResult result;

	private PartitionPlanTargets targets = PartitionPlanTargets.UNKNOWN;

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
					new PartitionPlanOptions(dialect, environment, baseTime,
							DefaultPartitionRows.reader(connection, dialect.createPartitionApplySupport(),
									dialect.createPartitionDdlFactory()),
							PartitionKey.resolver(connection, dialect.createPartitionApplySupport())));
			this.targets = targets(connection, dialect, result);
		});
		if (outputFile != null) {
			write(outputFile, PartitionPlanReport.toJson(result, targets));
		}
		info(PartitionPlanReport.toText(result, targets));
		if (failOnProblems && targets.hasRetirementErrors() && result.isSuccessful()) {
			throw new CommandException(
					"Partition maintenance plan has problems: the archive or drop of detached tables has errors");
		}
		if (failOnProblems && !result.isSuccessful()) {
			final Map<PartitionPolicyResult.Status, Integer> summary = result.summary();
			throw new CommandException("Partition maintenance plan has problems: unsupported "
					+ summary.get(PartitionPolicyResult.Status.UNSUPPORTED) + ", validation failed "
					+ summary.get(PartitionPolicyResult.Status.VALIDATION_FAILED));
		}
	}

	/**
	 * Reads the database identity and the OID of each resolved table, so that the
	 * plan can be approved. A part that cannot be read is left out.
	 */
	private PartitionPlanTargets targets(final Connection connection, final Dialect dialect,
			final PartitionMaintenanceResult result) throws SQLException {
		final PartitionApplySupport support = dialect.createPartitionApplySupport();
		if (support == null) {
			return PartitionPlanTargets.UNKNOWN;
		}
		final Map<String, ParentTableIdentity> parents = new LinkedHashMap<>();
		for (final PartitionPolicyResult policyResult : result.results()) {
			if (policyResult.tableName() == null) {
				continue;
			}
			final ParentTableIdentity parent = support.resolveParent(connection, policyResult.schemaName(),
					policyResult.tableName());
			if (parent != null) {
				parents.put(policyResult.policy().id(), parent);
			}
		}
		final DatabaseIdentity identity = support.identify(connection);
		final Map<String, PartitionRetirement.Plan> retirements = new LinkedHashMap<>();
		final FileRunRecorder records = new FileRunRecorder(runDirectory().toPath());
		final Instant now = result.baseTime();
		for (final PartitionPolicyResult policyResult : result.results()) {
			final PartitionPolicy policy = policyResult.policy();
			final ParentTableIdentity parent = parents.get(policy.id());
			if (policy.expiry() == null || !policy.expiry().retires() || parent == null) {
				continue;
			}
			retirements.put(policy.id(), PartitionRetirement.plan(connection, support,
					dialect.createPartitionDdlFactory(), policy, parent, identity, records, now, null));
		}
		return new PartitionPlanTargets(identity, parents, retirements);
	}

	/**
	 * @return directory of the apply records: the one set, or the default of the
	 *         apply under the directory of the policy file
	 */
	public File runDirectory() {
		if (runDirectory != null) {
			return runDirectory;
		}
		return new File(policyFile.getAbsoluteFile().getParentFile(),
				ApplyPartitionMaintenanceCommand.DEFAULT_RUN_DIRECTORY);
	}

	private static PartitionEnvironment observe(Connection connection) throws SQLException {
		final DatabaseMetaData metaData = connection.getMetaData();
		return new PartitionEnvironment(metaData.getDatabaseProductName(), metaData.getDatabaseProductVersion(), null);
	}

	/**
	 * Reads the tables to plan with; see {@link PartitionCatalogReader}.
	 */
	protected Catalog readCatalog(final Connection connection, final Dialect dialect,
			final List<PartitionPolicy> policies) {
		return PartitionCatalogReader.read(connection, dialect, policies);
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
