/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.schemas.diagnostics;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

import com.sqlapp.data.diagnostics.ConfigurationDiagnostic;
import com.sqlapp.data.diagnostics.DiagnosticFinding;
import com.sqlapp.data.diagnostics.DiagnosticSeverity;
import com.sqlapp.data.diagnostics.DiagnosticPolicy;
import com.sqlapp.data.diagnostics.DiagnosticPolicy.Application;
import com.sqlapp.data.diagnostics.DiagnosticPolicy.PolicyEvaluation;
import com.sqlapp.data.diagnostics.DiagnosticRule;
import com.sqlapp.data.diagnostics.DiagnosticScope;
import com.sqlapp.data.diagnostics.DiagnosticConfigurationException;
import com.sqlapp.data.diagnostics.DiagnosticTarget;
import com.sqlapp.data.diagnostics.EvidenceMethod;
import com.sqlapp.data.diagnostics.LiveDataCheck;
import com.sqlapp.data.diagnostics.RuleEvaluation;
import com.sqlapp.data.diagnostics.RuleOutcome;
import com.sqlapp.data.diagnostics.VerificationStatus;
import com.sqlapp.data.schemas.Catalog;
import com.sqlapp.data.schemas.CheckConstraint;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.ColumnRenameDeclaration;
import com.sqlapp.data.schemas.ColumnRenameDeclarationException;
import com.sqlapp.data.schemas.ColumnRenameDeclarations;
import com.sqlapp.data.schemas.ColumnRenameDetection;
import com.sqlapp.data.schemas.Constraint;
import com.sqlapp.data.schemas.DbCommonObject;
import com.sqlapp.data.schemas.DbObject;
import com.sqlapp.data.schemas.DbObjectDifference;
import com.sqlapp.data.schemas.DbObjectDifferenceCollection;
import com.sqlapp.data.schemas.DefaultSchemaEqualsHandler;
import com.sqlapp.data.schemas.Difference;
import com.sqlapp.data.schemas.EqualsHandler;
import com.sqlapp.data.schemas.ExcludeConstraint;
import com.sqlapp.data.schemas.ForeignKeyConstraint;
import com.sqlapp.data.schemas.Index;
import com.sqlapp.data.schemas.PartitionParent;
import com.sqlapp.data.schemas.PartitionScheme;
import com.sqlapp.data.schemas.ReferenceColumn;
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.SchemaObjectProperties;
import com.sqlapp.data.schemas.SchemaUtils;
import com.sqlapp.data.schemas.State;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.data.schemas.UniqueConstraint;
import com.sqlapp.data.schemas.diagnostics.ColumnTypes.Comparison;
import com.sqlapp.data.schemas.properties.CatalogNameProperty;
import com.sqlapp.data.schemas.properties.NameProperty;
import com.sqlapp.data.schemas.properties.SchemaNameProperty;
import com.sqlapp.data.schemas.properties.TableNameProperty;

/**
 * Diagnoses the risks of the structural changes between two Schema models of
 * one database. This is the high-level entry point of DDL risk diagnostics.
 * <p>
 * The changes are taken from the same schema diff that SQL generation uses. The
 * diagnostics are offline: no database is read and no SQL is executed. Each
 * in-scope change is evaluated by every applicable rule of
 * {@link DdlRiskRules}; every other change is kept as out of scope with its
 * reason. Hand-written SQL is not analyzed.
 * </p>
 *
 * <pre>
 * DdlRiskResult result = DdlRiskAnalyzer.analyze(before, after);
 * if (!result.policyPassed()) { ... }
 * </pre>
 *
 * The result is not a safety guarantee: NO_RISK_DETECTED only means that the
 * recorded rule found nothing under the recorded conditions.
 */
public final class DdlRiskAnalyzer {

	private DdlRiskAnalyzer() {
	}

	/** Analyzes with the default options. */
	public static DdlRiskResult analyze(final DbCommonObject<?> before, final DbCommonObject<?> after) {
		return analyze(before, after, DdlRiskOptions.defaults());
	}

	/**
	 * Analyzes the changes from {@code before} to {@code after}. Both must be a
	 * {@link Catalog}, a {@link Schema} or a {@link Table} of the same kind. The
	 * inputs are not modified.
	 *
	 * @throws DiagnosticConfigurationException when the policy or the database
	 *                                          conditions are invalid or missing
	 * @throws DdlRiskInputException            when the inputs cannot be diagnosed
	 */
	@SuppressWarnings({ "unchecked", "rawtypes" })
	public static DdlRiskResult analyze(final DbCommonObject<?> before, final DbCommonObject<?> after,
			final DdlRiskOptions options) {
		Objects.requireNonNull(before, "before");
		Objects.requireNonNull(after, "after");
		Objects.requireNonNull(options, "options");
		if (before.getClass() != after.getClass()
				|| !(before instanceof Catalog || before instanceof Schema || before instanceof Table)) {
			throw new DdlRiskInputException("Both inputs must be a Catalog, a Schema or a Table of the same kind: "
					+ before.getClass().getSimpleName() + ", " + after.getClass().getSimpleName());
		}
		final DiagnosticPolicy policy = options.policy();
		policy.validate(DdlRiskRules.ALL);
		final DatabaseCondition database = resolveDatabase(before, after, options);
		final EqualsHandler equalsHandler = options.equalsHandler() != null ? options.equalsHandler()
				: new DefaultSchemaEqualsHandler();
		final List<ConfigurationDiagnostic> renameDiagnostics = checkRenames(before, after, equalsHandler);
		final DbObjectDifference difference;
		try {
			difference = ((DbObject) before).diff((DbObject) after, equalsHandler);
		} catch (final ColumnRenameDeclarationException e) {
			throw new DiagnosticConfigurationException(e.getMessage());
		}
		final Walker walker = new Walker(equalsHandler, catalogOf(before), catalogOf(after));
		if (difference.getState().isChanged()) {
			walker.node(difference);
		}
		DdlRiskLiveData liveData = DdlRiskLiveData.NOT_PERFORMED;
		List<DiagnosticFinding> findings = walker.findings;
		VerificationStatus liveStatus = VerificationStatus.NOT_PERFORMED;
		if (options.liveData() != null) {
			final LiveDataChecks.Outcome outcome = LiveDataChecks.run(options.liveData(), database, walker.plans);
			liveData = outcome.liveData();
			findings = findings.stream().map(finding -> {
				final VerificationStatus status = outcome.statuses().get(finding.id());
				return status == null ? finding : finding.withLiveDataVerification(status);
			}).toList();
			liveStatus = LiveDataCheck.combine(outcome.statuses().values());
		}
		final Application application = policy.apply(findings);
		final List<String> notes = new ArrayList<>(options.inputNotes());
		notes.add(DdlRiskCoverage.COMPLETENESS_NOTE);
		final DdlRiskCoverage coverage = new DdlRiskCoverage(options.sqlFiles(),
				options.sqlFiles().isEmpty() ? "NOT_CHECKED_NONE_LISTED" : "NOT_ANALYZED",
				liveData.performed() ? DdlRiskCoverage.UNCHECKED_CATEGORIES_WITH_LIVE_DATA
						: DdlRiskCoverage.UNCHECKED_CATEGORIES,
				notes, liveStatus, equalsHandler.getColumnRenameDetection());
		final int indeterminate = (int) walker.evaluations.stream()
				.filter(evaluation -> evaluation.outcome() == RuleOutcome.INDETERMINATE).count();
		final List<ConfigurationDiagnostic> diagnostics = new ArrayList<>(renameDiagnostics);
		diagnostics.addAll(application.diagnostics());
		final PolicyEvaluation policyResult = policy.evaluate(application.findings(), indeterminate, diagnostics);
		final DdlRiskSummary summary = DdlRiskSummary.of(walker.changes, walker.evaluations, application.findings(),
				diagnostics, coverage);
		return new DdlRiskResult(DdlRiskRules.RULESET_ID, DdlRiskRules.RULESET_VERSION, DdlRiskRules.ALL, database,
				walker.changes, walker.evaluations, application.findings(), diagnostics, coverage, summary, policy,
				policyResult, liveData);
	}

	/**
	 * Configuration diagnostic code for a declared rename that is already applied.
	 */
	public static final String RENAME_ALREADY_APPLIED = "CONFIG_" + ColumnRenameDeclarations.RENAME_ALREADY_APPLIED;
	/** Configuration diagnostic code for a declared rename that matches nothing. */
	public static final String RENAME_UNUSED = "CONFIG_" + ColumnRenameDeclarations.RENAME_UNUSED;

	private static List<ConfigurationDiagnostic> checkRenames(final DbCommonObject<?> before,
			final DbCommonObject<?> after, final EqualsHandler equalsHandler) {
		try {
			equalsHandler.validateColumnRenameSettings();
			return equalsHandler.getColumnRenameDeclarations().check(before, after).warnings().stream()
					.map(warning -> new ConfigurationDiagnostic("CONFIG_" + warning.code(), DiagnosticSeverity.WARNING,
							warning.message(), null))
					.toList();
		} catch (final ColumnRenameDeclarationException e) {
			throw new DiagnosticConfigurationException(e.getMessage());
		}
	}

	// ---------------------------------------------------------------- database

	private record Product(String name, String version) {
	}

	static DatabaseCondition resolveDatabase(final DbCommonObject<?> before, final DbCommonObject<?> after,
			final DdlRiskOptions options) {
		return resolveDatabase(before, after, options.databaseProduct(), options.databaseVersion(), "before", "after",
				"DDL risk diagnostics compare two states of one database; "
						+ "use the migration assessment for a migration between products.");
	}

	/**
	 * Resolves the database product and versions of two inputs of one product.
	 *
	 * @param configuredProduct product from the options, or {@code null}
	 * @param configuredVersion version from the options, or {@code null}
	 * @param beforeLabel       name of the first input in messages
	 * @param afterLabel        name of the second input in messages
	 * @param crossProductHint  explanation appended when the products differ
	 */
	static DatabaseCondition resolveDatabase(final DbCommonObject<?> before, final DbCommonObject<?> after,
			final String configuredProduct, final String configuredVersion, final String beforeLabel,
			final String afterLabel, final String crossProductHint) {
		final Product from = product(before);
		final Product to = product(after);
		final String product;
		final boolean productFromOptions = configuredProduct != null;
		if (productFromOptions) {
			product = configuredProduct;
			checkContradiction("product", beforeLabel, from.name(), product);
			checkContradiction("product", afterLabel, to.name(), product);
		} else if (from.name() == null && to.name() == null) {
			throw missing("The database product is recorded in neither Schema XML file.");
		} else if (from.name() == null || to.name() == null) {
			throw missing("Only the " + (from.name() == null ? afterLabel : beforeLabel) + " Schema XML records the "
					+ "database product. It is not copied to the other input; set it for both inputs.");
		} else if (!from.name().equalsIgnoreCase(to.name())) {
			throw new DiagnosticConfigurationException("The inputs are of different database products (" + from.name()
					+ ", " + to.name() + "). " + crossProductHint);
		} else {
			product = to.name();
		}
		final String beforeVersion;
		final String afterVersion;
		final boolean versionFromOptions = configuredVersion != null;
		if (versionFromOptions) {
			checkVersion(beforeLabel, from.version(), configuredVersion);
			checkVersion(afterLabel, to.version(), configuredVersion);
			beforeVersion = configuredVersion;
			afterVersion = configuredVersion;
		} else if (from.version() == null && to.version() == null) {
			throw missing("The database version is recorded in neither Schema XML file.");
		} else if (from.version() == null || to.version() == null) {
			throw missing("Only the " + (from.version() == null ? afterLabel : beforeLabel) + " Schema XML records the "
					+ "database version. It is not copied to the other input; set it for both inputs.");
		} else {
			beforeVersion = from.version();
			afterVersion = to.version();
		}
		final String source = productFromOptions && versionFromOptions ? "OPTIONS"
				: productFromOptions || versionFromOptions ? "SCHEMA_AND_OPTIONS" : "SCHEMA";
		return new DatabaseCondition(product, beforeVersion, afterVersion, source);
	}

	private static DiagnosticConfigurationException missing(final String message) {
		return new DiagnosticConfigurationException(
				message + " Set databaseProduct and databaseVersion, for example: databaseProduct: PostgreSQL, "
						+ "databaseVersion: \"16\".");
	}

	private static void checkContradiction(final String what, final String side, final String recorded,
			final String configured) {
		if (recorded != null && !recorded.equalsIgnoreCase(configured)) {
			throw new DiagnosticConfigurationException("The " + side + " Schema XML records database " + what + " "
					+ recorded + ", which contradicts the configured " + configured + ".");
		}
	}

	private static void checkVersion(final String side, final String recorded, final String configured) {
		if (recorded == null) {
			return;
		}
		final String[] a = recorded.split("\\.");
		final String[] b = configured.split("\\.");
		for (int i = 0; i < Math.min(a.length, b.length); i++) {
			if (!a[i].strip().equals(b[i].strip())) {
				throw new DiagnosticConfigurationException("The " + side + " Schema XML records database version "
						+ recorded + ", which contradicts the configured " + configured + ".");
			}
		}
	}

	private static Product product(final DbCommonObject<?> object) {
		String name = null;
		Integer major = null;
		Integer minor = null;
		Integer revision = null;
		if (object instanceof Catalog catalog) {
			name = catalog.getProductName();
			major = catalog.getProductMajorVersion();
			minor = catalog.getProductMinorVersion();
			revision = catalog.getProductRevision();
		} else {
			final Schema schema = object instanceof Schema value ? value : ((Table) object).getSchema();
			if (schema != null) {
				name = schema.getProductName();
				major = schema.getProductMajorVersion();
				minor = schema.getProductMinorVersion();
				revision = schema.getProductRevision();
			}
		}
		String version = null;
		if (major != null) {
			version = major.toString();
			if (minor != null) {
				version += "." + minor;
				if (revision != null) {
					version += "." + revision;
				}
			}
		}
		return new Product(name == null || name.isBlank() ? null : name.strip(), version);
	}

	// ---------------------------------------------------------------- walk

	private static final String RENAME_NOTE = "The schema diff inferred a rename (columnRenameDetection INFER), "
			+ "so generated SQL renames the column and keeps its data. Confirm that a rename is intended.";

	private static final String DECLARED_RENAME_NOTE = "Declared rename (columnRenameDetection EXPLICIT); generated "
			+ "SQL renames the column and keeps its data.";

	/** Collects changes, evaluations and raw findings in diff order. */
	private static final class Walker {
		final List<SchemaChange> changes = new ArrayList<>();
		final List<RuleEvaluation> evaluations = new ArrayList<>();
		final List<DiagnosticFinding> findings = new ArrayList<>();
		final List<LiveDataChecks.Plan> plans = new ArrayList<>();
		/** Table before the change of the modified table being walked. */
		private Table beforeTable;
		private int changeSequence;
		private int findingSequence;
		private final EqualsHandler equalsHandler;
		private final RenameSource renameSource;
		private final Catalog beforeCatalog;
		private final Catalog afterCatalog;

		Walker(final EqualsHandler equalsHandler, final Catalog beforeCatalog, final Catalog afterCatalog) {
			this.equalsHandler = equalsHandler;
			this.beforeCatalog = beforeCatalog;
			this.afterCatalog = afterCatalog;
			this.renameSource = equalsHandler.getColumnRenameDetection() == ColumnRenameDetection.EXPLICIT
					? RenameSource.DECLARED
					: RenameSource.INFERRED;
		}

		private String renameNote(final Table table, final Column before) {
			if (renameSource == RenameSource.INFERRED) {
				return RENAME_NOTE;
			}
			final ColumnRenameDeclaration declaration = equalsHandler.getColumnRenameDeclarations().find(table,
					before.getName());
			return declaration == null || declaration.note() == null ? DECLARED_RENAME_NOTE
					: DECLARED_RENAME_NOTE + " Note: " + declaration.note();
		}

		void node(final DbObjectDifference difference) {
			final Object object = difference.getTarget() != null ? difference.getTarget() : difference.getOriginal();
			if (object instanceof Table) {
				table(difference);
			} else if (object instanceof Schema schema) {
				schema(difference, schema);
			} else if (object instanceof Catalog catalog) {
				final List<String> properties = children(difference);
				if (!properties.isEmpty()) {
					outOfScope(SchemaChangeKind.MODIFY_CATALOG,
							new DiagnosticTarget(null, null, "CATALOG", null, catalog.getName()), null,
							OutOfScopeReason.NO_APPLICABLE_RULE, properties, null, null, null);
				}
			} else {
				other(difference, OutOfScopeReason.UNSUPPORTED_OBJECT_TYPE);
			}
		}

		/**
		 * Walks child objects and returns the names of the changed scalar properties.
		 */
		private List<String> children(final DbObjectDifference difference) {
			final List<String> scalars = new ArrayList<>();
			for (final Map.Entry<String, Difference<?>> entry : difference.getChangedProperties().entrySet()) {
				final Difference<?> value = entry.getValue();
				if (value instanceof DbObjectDifferenceCollection collection) {
					for (final DbObjectDifference child : collection.getList()) {
						if (child.getState().isChanged()) {
							node(child);
						}
					}
				} else if (value instanceof DbObjectDifference child) {
					node(child);
				} else {
					scalars.add(entry.getKey());
				}
			}
			return scalars;
		}

		private void schema(final DbObjectDifference difference, final Schema schema) {
			final DiagnosticTarget target = new DiagnosticTarget(schema.getCatalogName(), schema.getName(), "SCHEMA",
					null, null);
			if (difference.getState() == State.Added) {
				outOfScope(SchemaChangeKind.ADD_SCHEMA, target, null, OutOfScopeReason.NEW_OBJECT, List.of(), null,
						null, "A new schema and its objects have no existing rows.");
				for (final Table table : schema.getTables()) {
					checkSharedPartitionFunction(null, table);
				}
			} else if (difference.getState() == State.Deleted) {
				outOfScope(SchemaChangeKind.DROP_SCHEMA, target, null, OutOfScopeReason.NO_APPLICABLE_RULE, List.of(),
						null, null, "The tables of the dropped schema are diagnosed as dropped tables.");
				for (final Table table : schema.getTables()) {
					dropTable(table, "The table is dropped with its schema.");
				}
			} else {
				final List<String> properties = children(difference);
				if (!properties.isEmpty()) {
					outOfScope(SchemaChangeKind.MODIFY_SCHEMA, target, null, OutOfScopeReason.NO_APPLICABLE_RULE,
							properties, null, null, null);
				}
			}
		}

		private void table(final DbObjectDifference difference) {
			final Table before = (Table) difference.getOriginal();
			final Table after = (Table) difference.getTarget();
			if (difference.getState() == State.Added) {
				outOfScope(SchemaChangeKind.ADD_TABLE, tableTarget(after), null, OutOfScopeReason.NEW_OBJECT, List.of(),
						null, null, "A new table has no existing rows; its columns and constraints are not "
								+ "subject to the data-dependent rules.");
				checkSharedPartitionFunction(null, after);
				return;
			}
			if (difference.getState() == State.Deleted) {
				dropTable(before, null);
				return;
			}
			beforeTable = before;
			final boolean comparePartitions = DefaultSchemaEqualsHandler.isComparePartitions(difference);
			final boolean partitionParentChanged = comparePartitions && difference.getChangedProperties()
					.containsKey(SchemaObjectProperties.PARTITION_PARENT.getLabel());
			final boolean attach = partitionParentChanged && !isPartition(before) && isPartition(after);
			final boolean detach = partitionParentChanged && isPartition(before) && !isPartition(after);
			final List<DbObjectDifference> columns = new ArrayList<>();
			final List<DbObjectDifference> constraints = new ArrayList<>();
			final List<DbObjectDifference> indexes = new ArrayList<>();
			final List<DbObjectDifference> others = new ArrayList<>();
			final List<String> scalars = new ArrayList<>();
			for (final Map.Entry<String, Difference<?>> entry : difference.getChangedProperties().entrySet()) {
				final Difference<?> value = entry.getValue();
				final List<DbObjectDifference> items = new ArrayList<>();
				if (value instanceof DbObjectDifferenceCollection collection) {
					collection.getList().stream().filter(child -> child.getState().isChanged()).forEach(items::add);
				} else if (value instanceof DbObjectDifference child) {
					items.add(child);
				} else {
					scalars.add(entry.getKey());
					continue;
				}
				for (final DbObjectDifference item : items) {
					final Object object = item.getTarget() != null ? item.getTarget() : item.getOriginal();
					if (object instanceof PartitionParent && (attach || detach || !comparePartitions)) {
						continue;
					}
					if (object instanceof Column) {
						columns.add(item);
					} else if (object instanceof Constraint) {
						constraints.add(item);
					} else if (object instanceof Index) {
						indexes.add(item);
					} else {
						others.add(item);
					}
				}
			}
			if (attach) {
				attachPartition(before, after);
			} else if (detach) {
				detachPartition(before, after);
			}
			checkSharedPartitionFunction(before, after);
			columns.forEach(item -> column(after, item));
			final Map<List<Object>, String> uniqueFindings = new HashMap<>();
			constraints.forEach(item -> constraint(after, item, uniqueFindings));
			indexes.forEach(item -> index(after, item, uniqueFindings));
			others.forEach(item -> other(item, OutOfScopeReason.UNSUPPORTED_OBJECT_TYPE));
			if (!scalars.isEmpty()) {
				outOfScope(SchemaChangeKind.MODIFY_TABLE, tableTarget(after), previous(before, after),
						OutOfScopeReason.NO_APPLICABLE_RULE, scalars, null, null, null);
			}
		}

		private void attachPartition(final Table before, final Table after) {
			final DiagnosticTarget target = tableTarget(after);
			final String changeId = inScope(SchemaChangeKind.ATTACH_PARTITION, target, null,
					List.of(SchemaObjectProperties.PARTITION_PARENT.getLabel()), "(not a partition)",
					parentName(after), null);
			risk(DdlRiskRules.ATTACH_PARTITION, changeId, target,
					"Attaching checks every row of the table against the bound of the partition, and fails when a row "
							+ "is outside it. While it runs, the partitioned table is locked; on some products a "
							+ "default partition is also scanned for rows of the bound.",
					"Confirm that every row is inside the bound and that no row of a default partition falls into it. "
							+ "Where the product skips the row check for a CHECK constraint equal to the bound, add "
							+ "the constraint beforehand.",
					null);
		}

		private void detachPartition(final Table before, final Table after) {
			final DiagnosticTarget target = tableTarget(after);
			final String changeId = inScope(SchemaChangeKind.DETACH_PARTITION, target, null,
					List.of(SchemaObjectProperties.PARTITION_PARENT.getLabel()), parentName(before),
					"(not a partition)", null);
			risk(DdlRiskRules.DETACH_PARTITION, changeId, target,
					"The rows of the partition are kept, but they are no longer read or written through the "
							+ "partitioned table. Detaching locks the partitioned table; some products can detach "
							+ "without blocking readers and writers.",
					"Confirm that queries and writes through the partitioned table no longer need these rows, and "
							+ "schedule the detach for a time when the lock is acceptable.",
					null);
		}

		private void checkSharedPartitionFunction(final Table before, final Table after) {
			if (after == null || afterCatalog == null) {
				return;
			}
			final String afterFunction = partitionFunctionOf(after, afterCatalog);
			if (afterFunction == null) {
				return;
			}
			final String beforeFunction = before == null ? null : partitionFunctionOf(before, beforeCatalog);
			if (before != null && afterFunction.equalsIgnoreCase(beforeFunction)) {
				return;
			}
			final List<String> others = new ArrayList<>();
			for (final Schema schema : afterCatalog.getSchemas()) {
				for (final Table other : schema.getTables()) {
					if (other == after) {
						continue;
					}
					if (Objects.equals(other.getSchemaName(), after.getSchemaName())
							&& Objects.equals(other.getName(), after.getName())) {
						continue;
					}
					final String otherFunction = partitionFunctionOf(other, afterCatalog);
					if (afterFunction.equalsIgnoreCase(otherFunction)) {
						others.add(other.getSchemaName() == null ? other.getName()
								: other.getSchemaName() + "." + other.getName());
					}
				}
			}
			if (others.isEmpty()) {
				return;
			}
			final DiagnosticTarget target = tableTarget(after);
			final String changeId = inScope(SchemaChangeKind.SHARE_PARTITION_FUNCTION, target, null,
					List.of(SchemaObjectProperties.PARTITIONING.getLabel()), beforeFunction, afterFunction, null);
			risk(DdlRiskRules.SHARE_PARTITION_FUNCTION, changeId, target,
					"Partition function " + afterFunction + " is shared with " + String.join(", ", others)
							+ ". Maintaining the function (SPLIT or MERGE RANGE) changes every table on it, and "
							+ "updating those tables while the function is maintained causes deadlocks.",
					"Give each partitioned table its own partition function and partition scheme.", null);
		}

		private void dropTable(final Table table, final String note) {
			final DiagnosticTarget target = tableTarget(table);
			final String changeId = inScope(SchemaChangeKind.DROP_TABLE, target, null, List.of(),
					table.getColumns().size() + " column(s)", null, note);
			risk(DdlRiskRules.DROP_TABLE, changeId, target,
					"Dropping the table deletes all of its rows. Whether the table is empty is not verified.",
					"Confirm that the table is no longer needed and that its data is archived or migrated. "
							+ "Suppress the finding with a reason when the drop is intended.",
					note);
		}

		private void column(final Table table, final DbObjectDifference difference) {
			final Column before = (Column) difference.getOriginal();
			final Column after = (Column) difference.getTarget();
			if (difference.getState() == State.Deleted) {
				final DiagnosticTarget target = columnTarget(table, before);
				final String changeId = inScope(SchemaChangeKind.DROP_COLUMN, target, null, List.of(),
						ColumnTypes.describe(before), null, null);
				risk(DdlRiskRules.DROP_COLUMN, changeId, target, "Dropping the column deletes its values in every row.",
						"Confirm that the values are no longer needed or are migrated. Suppress the finding with a "
								+ "reason when the drop is intended.",
						null);
				return;
			}
			if (difference.getState() == State.Added) {
				final DiagnosticTarget target = columnTarget(table, after);
				if (!after.isNotNull()) {
					outOfScope(SchemaChangeKind.ADD_COLUMN, target, null, OutOfScopeReason.NO_APPLICABLE_RULE,
							List.of(), null, ColumnTypes.describe(after),
							"A nullable column needs no value for " + "existing rows.");
					return;
				}
				final String changeId = inScope(SchemaChangeKind.ADD_COLUMN, target, null, List.of(), null,
						ColumnTypes.describe(after), null);
				final String findingId = evaluate(DdlRiskRules.ADD_NOT_NULL_COLUMN, changeId, target,
						DefaultValues.classify(after),
						"Add a constant default, add the column as nullable and fill it before setting NOT NULL, "
								+ "or confirm that the table is empty.");
				if (findingId != null) {
					plans.add(LiveDataChecks.rowCount(findingId, DdlRiskRules.ADD_NOT_NULL_COLUMN.id(), changeId,
							beforeTable));
				}
				return;
			}
			final DiagnosticTarget target = columnTarget(table, after);
			final boolean renamed = !Objects.equals(before.getName(), after.getName());
			final DiagnosticTarget previous = renamed ? columnTarget(table, before) : null;
			final SchemaChangeKind kind = renamed ? SchemaChangeKind.RENAME_COLUMN : SchemaChangeKind.MODIFY_COLUMN;
			final List<String> properties = new ArrayList<>(difference.getChangedProperties().keySet());
			final boolean typeChanged = ColumnTypes.typeChanged(before, after);
			final boolean notNullAdded = !before.isNotNull() && after.isNotNull();
			final String note = renamed ? renameNote(table, before) : null;
			if (!typeChanged && !notNullAdded) {
				outOfScope(kind, target, previous, OutOfScopeReason.NO_APPLICABLE_RULE, properties,
						ColumnTypes.describe(before), ColumnTypes.describe(after), note);
				return;
			}
			final String changeId = inScope(kind, target, previous, properties, ColumnTypes.describe(before),
					ColumnTypes.describe(after), note);
			if (typeChanged) {
				final String findingId = evaluate(DdlRiskRules.NARROWING_TYPE_CHANGE, changeId, target,
						ColumnTypes.compare(before, after),
						"Check that every stored value fits the new type, for example its maximum length, range and "
								+ "convertibility, before applying the change.");
				if (findingId != null) {
					plans.add(LiveDataChecks.typeChange(findingId, DdlRiskRules.NARROWING_TYPE_CHANGE.id(), changeId,
							beforeTable, before, after));
				}
			}
			if (notNullAdded) {
				final String findingId = evaluate(DdlRiskRules.SET_NOT_NULL, changeId, target,
						Comparison.risk("Rows whose value is NULL make the change fail."),
						"Fill or delete the NULL values before applying the change, or keep the column nullable.");
				plans.add(LiveDataChecks.nullCount(findingId, DdlRiskRules.SET_NOT_NULL.id(), changeId, beforeTable,
						before.getName()));
			}
		}

		private void constraint(final Table table, final DbObjectDifference difference,
				final Map<List<Object>, String> uniqueFindings) {
			final Constraint before = (Constraint) difference.getOriginal();
			final Constraint after = (Constraint) difference.getTarget();
			final Constraint current = after != null ? after : before;
			final DiagnosticTarget target = constraintTarget(table, current);
			final List<String> properties = new ArrayList<>(difference.getChangedProperties().keySet());
			final SchemaChangeKind kind = difference.getState() == State.Added ? SchemaChangeKind.ADD_CONSTRAINT
					: difference.getState() == State.Deleted ? SchemaChangeKind.DROP_CONSTRAINT
							: SchemaChangeKind.MODIFY_CONSTRAINT;
			if (difference.getState() == State.Deleted) {
				outOfScope(kind, target, null, OutOfScopeReason.NO_APPLICABLE_RULE, properties, null, null, null);
				return;
			}
			if (current instanceof ForeignKeyConstraint foreignKey) {
				foreignKey(table, difference, before, foreignKey, target, kind, properties);
				return;
			}
			if (current instanceof CheckConstraint check) {
				check(table, difference, before, check, target, kind, properties);
				return;
			}
			if (!(current instanceof UniqueConstraint unique)) {
				final OutOfScopeReason reason = current instanceof ExcludeConstraint
						? OutOfScopeReason.RULE_NOT_IMPLEMENTED
						: OutOfScopeReason.UNSUPPORTED_OBJECT_TYPE;
				outOfScope(kind, target, null, reason, properties, null, null,
						reason == OutOfScopeReason.RULE_NOT_IMPLEMENTED
								? "Existing rows can violate the new constraint; this rule is not implemented yet and "
										+ "no absence of violations is inferred."
								: null);
				return;
			}
			if (difference.getState() == State.Modified && !redefinesUniqueness(properties)) {
				outOfScope(kind, target, null, OutOfScopeReason.NO_APPLICABLE_RULE, properties, null, null, null);
				return;
			}
			final String changeId = inScope(kind, target, previous(before, after), properties, null,
					describeColumns(unique.getColumns()), null);
			final String findingId = risk(DdlRiskRules.ADD_UNIQUENESS, changeId, target,
					"Existing rows with duplicate key values" + (unique.isPrimaryKey() ? " or NULL keys" : "")
							+ " make the change fail; the result also depends on the database's NULL handling for "
							+ "unique keys.",
					"Check the existing rows for duplicate and NULL key values before applying the change.", null);
			uniqueFindings.put(List.of(nullToEmpty(unique.getName()), columnNames(unique.getColumns())), findingId);
			plans.add(LiveDataChecks.uniqueness(findingId, DdlRiskRules.ADD_UNIQUENESS.id(), changeId, beforeTable,
					keyNames(unique.getColumns()), unique.isPrimaryKey(), null));
		}

		private void foreignKey(final Table table, final DbObjectDifference difference, final Constraint before,
				final ForeignKeyConstraint foreignKey, final DiagnosticTarget target, final SchemaChangeKind kind,
				final List<String> properties) {
			if (difference.getState() == State.Modified && properties.stream().map(n -> n.toLowerCase(Locale.ROOT))
					.noneMatch(n -> n.contains("column") || n.contains("related") || n.contains("match"))) {
				outOfScope(kind, target, null, OutOfScopeReason.NO_APPLICABLE_RULE, properties, null, null,
						"Only the actions or the deferrability changed; existing rows are not validated again.");
				return;
			}
			final String changeId = inScope(kind, target, previous(before, foreignKey), properties, null,
					describeColumns(foreignKey.getColumns()) + " -> " + nullToEmpty(foreignKey.getRelatedTableName())
							+ describeColumns(foreignKey.getRelatedColumns()),
					null);
			if (notEnforced(foreignKey, changeId, DdlRiskRules.ADD_FOREIGN_KEY)) {
				return;
			}
			final String findingId = risk(DdlRiskRules.ADD_FOREIGN_KEY, changeId, target,
					"Existing rows whose key has no referenced row make the change fail.",
					"Delete or fix the rows without a referenced row, or add the missing referenced rows, before "
							+ "applying the change.",
					null);
			final Table referenced = beforeTable.getSchema() == null ? null
					: SchemaUtils.getTableOnlyFromParent(foreignKey.getRelatedTableSchemaName(),
							foreignKey.getRelatedTableName(), beforeTable);
			final boolean referencedNew = beforeTable.getSchema() != null && referenced == null;
			plans.add(LiveDataChecks.foreignKey(findingId, DdlRiskRules.ADD_FOREIGN_KEY.id(), changeId, beforeTable,
					keyNames(foreignKey.getColumns()), foreignKey.getRelatedTableSchemaName(),
					foreignKey.getRelatedTableName(), keyNames(foreignKey.getRelatedColumns()), referencedNew,
					foreignKey.getMatchOption() == null ? null
							: foreignKey.getMatchOption().name().toUpperCase(Locale.ROOT)));
		}

		private void check(final Table table, final DbObjectDifference difference, final Constraint before,
				final CheckConstraint check, final DiagnosticTarget target, final SchemaChangeKind kind,
				final List<String> properties) {
			if (difference.getState() == State.Modified && properties.stream().map(n -> n.toLowerCase(Locale.ROOT))
					.noneMatch(n -> n.contains("expression") || n.contains("column"))) {
				outOfScope(kind, target, null, OutOfScopeReason.NO_APPLICABLE_RULE, properties, null, null, null);
				return;
			}
			final String changeId = inScope(kind, target, previous(before, check), properties, null,
					check.getExpression(), null);
			if (notEnforced(check, changeId, DdlRiskRules.ADD_CHECK)) {
				return;
			}
			final String findingId = risk(DdlRiskRules.ADD_CHECK, changeId, target,
					"Existing rows for which the expression is false make the change fail.",
					"Fix the rows that violate the expression before applying the change.", null);
			plans.add(LiveDataChecks.check(findingId, DdlRiskRules.ADD_CHECK.id(), changeId, beforeTable,
					check.getExpression()));
		}

		/** Records NO_RISK_DETECTED for a disabled or not-enforced constraint. */
		private boolean notEnforced(final Constraint constraint, final String changeId, final DiagnosticRule rule) {
			if (constraint.isEnable() && !Boolean.FALSE.equals(constraint.getEnforced())) {
				return false;
			}
			evaluations.add(new RuleEvaluation(rule.id(), rule.version(), changeId, RuleOutcome.NO_RISK_DETECTED,
					EvidenceMethod.STATIC_SCHEMA, List.of(),
					"The constraint is " + (constraint.isEnable() ? "not enforced" : "disabled")
							+ "; the database does not validate existing rows."));
			return true;
		}

		private void index(final Table table, final DbObjectDifference difference,
				final Map<List<Object>, String> uniqueFindings) {
			final Index before = (Index) difference.getOriginal();
			final Index after = (Index) difference.getTarget();
			final Index current = after != null ? after : before;
			final DiagnosticTarget target = indexTarget(table, current);
			final List<String> properties = new ArrayList<>(difference.getChangedProperties().keySet());
			final SchemaChangeKind kind = difference.getState() == State.Added ? SchemaChangeKind.ADD_INDEX
					: difference.getState() == State.Deleted ? SchemaChangeKind.DROP_INDEX
							: SchemaChangeKind.MODIFY_INDEX;
			final boolean newUniqueness = after != null && after.isUnique()
					&& (difference.getState() == State.Added || !before.isUnique() || redefinesUniqueness(properties));
			if (!newUniqueness) {
				outOfScope(kind, target, null, OutOfScopeReason.NO_APPLICABLE_RULE, properties, null, null, null);
				return;
			}
			final String note = after.getWhere() != null
					? "Partial index: the predicate and NULL semantics are not verified against live data."
					: null;
			final String changeId = inScope(kind, target, previous(before, after), properties, null,
					"UNIQUE " + describeColumns(after.getColumns()), note);
			final String shared = uniqueFindings
					.get(List.of(nullToEmpty(after.getName()), columnNames(after.getColumns())));
			if (shared != null) {
				evaluations.add(new RuleEvaluation(DdlRiskRules.ADD_UNIQUENESS.id(),
						DdlRiskRules.ADD_UNIQUENESS.version(), changeId, RuleOutcome.RISK_DETECTED,
						EvidenceMethod.STATIC_SCHEMA, List.of(shared),
						"The index backs the unique constraint of the same name and columns; the risk is reported "
								+ "once, by finding " + shared + "."));
				return;
			}
			final String findingId = risk(DdlRiskRules.ADD_UNIQUENESS, changeId, target,
					"Existing rows with duplicate key values make the unique index fail; the result also depends on "
							+ "the database's NULL handling for unique keys.",
					"Check the existing rows for duplicate key values before applying the change.", note);
			plans.add(LiveDataChecks.uniqueness(findingId, DdlRiskRules.ADD_UNIQUENESS.id(), changeId, beforeTable,
					keyNames(after.getColumns()), false,
					after.getWhere() != null ? "Partial index: the predicate is not evaluated against live data."
							: null));
		}

		private void other(final DbObjectDifference difference, final OutOfScopeReason reason) {
			final Object object = difference.getTarget() != null ? difference.getTarget() : difference.getOriginal();
			final SchemaChangeKind kind = difference.getState() == State.Added ? SchemaChangeKind.ADD_OBJECT
					: difference.getState() == State.Deleted ? SchemaChangeKind.DROP_OBJECT
							: SchemaChangeKind.MODIFY_OBJECT;
			final List<String> properties = difference.getState() == State.Modified
					? new ArrayList<>(difference.getChangedProperties().keySet())
					: List.of();
			outOfScope(kind, objectTarget(object), null, reason, properties, null, null, null);
		}

		private static boolean redefinesUniqueness(final List<String> properties) {
			return properties.stream().map(name -> name.toLowerCase(Locale.ROOT))
					.anyMatch(name -> name.contains("column") || name.contains("primary") || name.equals("unique")
							|| name.equals("where") || name.contains("expression"));
		}

		// ---------------------------------------------------------- records

		private String inScope(final SchemaChangeKind kind, final DiagnosticTarget target,
				final DiagnosticTarget previous, final List<String> properties, final String before, final String after,
				final String note) {
			final String changeId = nextChangeId();
			changes.add(new SchemaChange(changeId, kind, target, previous, DiagnosticScope.IN_SCOPE, null, properties,
					before, after, note, source(kind)));
			return changeId;
		}

		private void outOfScope(final SchemaChangeKind kind, final DiagnosticTarget target,
				final DiagnosticTarget previous, final OutOfScopeReason reason, final List<String> properties,
				final String before, final String after, final String note) {
			changes.add(new SchemaChange(nextChangeId(), kind, target, previous, DiagnosticScope.OUT_OF_SCOPE, reason,
					properties, before, after, note, source(kind)));
		}

		private RenameSource source(final SchemaChangeKind kind) {
			return kind == SchemaChangeKind.RENAME_COLUMN ? renameSource : null;
		}

		private String nextChangeId() {
			return String.format(Locale.ROOT, "C%04d", ++changeSequence);
		}

		/** @return the finding ID when a risk is detected, otherwise {@code null} */
		private String evaluate(final DiagnosticRule rule, final String changeId, final DiagnosticTarget target,
				final Comparison comparison, final String action) {
			if (comparison.outcome() == RuleOutcome.RISK_DETECTED) {
				return risk(rule, changeId, target, comparison.reason(), action, null);
			}
			evaluations.add(new RuleEvaluation(rule.id(), rule.version(), changeId, comparison.outcome(),
					EvidenceMethod.STATIC_SCHEMA, List.of(), comparison.reason()));
			return null;
		}

		private String risk(final DiagnosticRule rule, final String changeId, final DiagnosticTarget target,
				final String reason, final String action, final String note) {
			final String findingId = String.format(Locale.ROOT, "F%04d", ++findingSequence);
			findings.add(new DiagnosticFinding(findingId, rule.id(), changeId, target, rule.defaultSeverity(),
					rule.defaultSeverity(), EvidenceMethod.STATIC_SCHEMA, reason, action, null, rule.requiresLiveData(),
					rule.liveDataChecks(), VerificationStatus.NOT_PERFORMED, null, Map.of()));
			evaluations.add(new RuleEvaluation(rule.id(), rule.version(), changeId, RuleOutcome.RISK_DETECTED,
					EvidenceMethod.STATIC_SCHEMA, List.of(findingId), note));
			return findingId;
		}
	}

	// ---------------------------------------------------------------- targets

	private static Catalog catalogOf(final DbCommonObject<?> object) {
		if (object instanceof Catalog catalog) {
			return catalog;
		}
		if (object instanceof DbObject<?> dbObject) {
			return dbObject.getAncestor(Catalog.class);
		}
		return null;
	}

	private static String partitionFunctionOf(final Table table, final Catalog catalog) {
		if (table == null || table.getPartitioning() == null) {
			return null;
		}
		final String schemeName = table.getPartitioning().getPartitionSchemeName();
		if (schemeName == null || schemeName.isBlank()) {
			return null;
		}
		if (catalog != null) {
			for (final PartitionScheme scheme : catalog.getPartitionSchemes()) {
				if (schemeName.equalsIgnoreCase(scheme.getName()) && scheme.getPartitionFunctionName() != null
						&& !scheme.getPartitionFunctionName().isBlank()) {
					return scheme.getPartitionFunctionName();
				}
			}
		}
		return schemeName;
	}

	private static boolean isPartition(final Table table) {
		return table != null && table.getPartitionParent() != null
				&& table.getPartitionParent().getTableName() != null;
	}

	private static String parentName(final Table table) {
		final PartitionParent parent = table.getPartitionParent();
		return parent.getSchemaName() == null ? parent.getTableName()
				: parent.getSchemaName() + "." + parent.getTableName();
	}

	private static DiagnosticTarget tableTarget(final Table table) {
		return new DiagnosticTarget(table.getCatalogName(), table.getSchemaName(), "TABLE", null, table.getName());
	}

	private static DiagnosticTarget columnTarget(final Table table, final Column column) {
		return new DiagnosticTarget(table.getCatalogName(), table.getSchemaName(), "COLUMN", table.getName(),
				column.getName());
	}

	private static DiagnosticTarget constraintTarget(final Table table, final Constraint constraint) {
		final String type;
		if (constraint instanceof UniqueConstraint unique) {
			type = unique.isPrimaryKey() ? "PRIMARY_KEY" : "UNIQUE_CONSTRAINT";
		} else if (constraint instanceof CheckConstraint) {
			type = "CHECK_CONSTRAINT";
		} else if (constraint instanceof ForeignKeyConstraint) {
			type = "FOREIGN_KEY";
		} else {
			type = typeName(constraint);
		}
		return new DiagnosticTarget(table.getCatalogName(), table.getSchemaName(), type, table.getName(),
				constraint.getName());
	}

	private static DiagnosticTarget indexTarget(final Table table, final Index index) {
		return new DiagnosticTarget(table.getCatalogName(), table.getSchemaName(), "INDEX", table.getName(),
				index.getName());
	}

	private static DiagnosticTarget objectTarget(final Object object) {
		final String catalog = object instanceof CatalogNameProperty<?> value ? value.getCatalogName() : null;
		final String schema = object instanceof SchemaNameProperty<?> value ? value.getSchemaName() : null;
		final String parent = object instanceof TableNameProperty<?> value ? value.getTableName() : null;
		final String name = object instanceof NameProperty<?> value ? value.getName() : null;
		return new DiagnosticTarget(catalog, schema, typeName(object), parent, name);
	}

	private static DiagnosticTarget previous(final Object before, final Object after) {
		if (before == null || after == null) {
			return null;
		}
		final String beforeName = before instanceof NameProperty<?> value ? value.getName() : null;
		final String afterName = after instanceof NameProperty<?> value ? value.getName() : null;
		return Objects.equals(beforeName, afterName) ? null : objectTarget(before);
	}

	/** {@code ForeignKeyConstraint} becomes {@code FOREIGN_KEY_CONSTRAINT}. */
	private static String typeName(final Object object) {
		return object.getClass().getSimpleName().replaceAll("([a-z0-9])([A-Z])", "$1_$2").toUpperCase(Locale.ROOT);
	}

	private static List<String> columnNames(final List<? extends NameProperty<?>> columns) {
		return columns.stream().map(column -> nullToEmpty(column.getName())).toList();
	}

	/** Key column names; {@code null} for an element without a name. */
	private static List<String> keyNames(final List<? extends NameProperty<?>> columns) {
		return columns.stream().map(column -> column.getName()).toList();
	}

	private static String describeColumns(final List<? extends NameProperty<?>> columns) {
		return "(" + String.join(", ", columnNames(columns)) + ")";
	}

	private static String nullToEmpty(final String value) {
		return value == null ? "" : value;
	}
}
