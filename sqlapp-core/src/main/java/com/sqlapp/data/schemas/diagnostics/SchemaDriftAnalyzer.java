/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.schemas.diagnostics;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

import com.sqlapp.data.diagnostics.ConfigurationDiagnostic;
import com.sqlapp.data.diagnostics.DiagnosticConfigurationException;
import com.sqlapp.data.diagnostics.DiagnosticFinding;
import com.sqlapp.data.diagnostics.DiagnosticPolicy;
import com.sqlapp.data.diagnostics.DiagnosticPolicy.Application;
import com.sqlapp.data.diagnostics.DiagnosticPolicy.PolicyEvaluation;
import com.sqlapp.data.diagnostics.DiagnosticRule;
import com.sqlapp.data.diagnostics.DiagnosticScope;
import com.sqlapp.data.diagnostics.DiagnosticTarget;
import com.sqlapp.data.diagnostics.EvidenceMethod;
import com.sqlapp.data.diagnostics.RuleEvaluation;
import com.sqlapp.data.diagnostics.RuleOutcome;
import com.sqlapp.data.diagnostics.VerificationStatus;
import com.sqlapp.data.schemas.Catalog;
import com.sqlapp.data.schemas.CheckConstraint;
import com.sqlapp.data.schemas.Column;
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
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.SchemaObjectProperties;
import com.sqlapp.data.schemas.SchemaProperties;
import com.sqlapp.data.schemas.Sequence;
import com.sqlapp.data.schemas.State;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.data.schemas.UniqueConstraint;
import com.sqlapp.data.schemas.properties.NameProperty;

/**
 * Checks whether an actual Schema still matches the expected Schema. This is
 * the high-level entry point of the drift match check.
 * <p>
 * The comparison uses the same schema diff as SQL generation and is offline:
 * both sides are models, typically the expected Schema XML and the metadata
 * read from the database. Tables, columns, constraints, indexes, views,
 * materialized views and sequences are evaluated by {@link SchemaDriftRules};
 * every other difference is kept as out of scope. Expression text (defaults,
 * CHECK conditions, view statements, index predicates) is not normalized: a
 * difference that remains after ignoring whitespace and enclosing parentheses
 * is {@code INDETERMINATE}, not drift.
 * </p>
 *
 * <pre>
 * SchemaDriftResult result = SchemaDriftAnalyzer.analyze(expected, actual);
 * if (!result.policyPassed()) { ... }
 * </pre>
 *
 * The result is not a guarantee: NO_RISK_DETECTED only means that the recorded
 * rule found no difference under the recorded conditions.
 * <p>
 * {@link com.sqlapp.data.schemas.migration.SchemaCompatibilityAnalyzer} is a
 * different check and is not affected.
 * </p>
 *
 * @see com.sqlapp.data.schemas.migration.SchemaCompatibilityAnalyzer
 */
public final class SchemaDriftAnalyzer {

	private SchemaDriftAnalyzer() {
	}

	/** Checks with the default options. */
	public static SchemaDriftResult analyze(final DbCommonObject<?> expected, final DbCommonObject<?> actual) {
		return analyze(expected, actual, SchemaDriftOptions.defaults());
	}

	/**
	 * Compares {@code actual} with {@code expected}. Both must be a
	 * {@link Catalog}, a {@link Schema} or a {@link Table} of the same kind. The
	 * inputs are not modified.
	 *
	 * @throws DiagnosticConfigurationException when the policy or the database
	 *                                          conditions are invalid or missing
	 * @throws DdlRiskInputException            when the inputs cannot be compared
	 */
	public static SchemaDriftResult analyze(final DbCommonObject<?> expected, final DbCommonObject<?> actual,
			final SchemaDriftOptions options) {
		Objects.requireNonNull(expected, "expected");
		Objects.requireNonNull(actual, "actual");
		Objects.requireNonNull(options, "options");
		if (expected.getClass() != actual.getClass()
				|| !(expected instanceof Catalog || expected instanceof Schema || expected instanceof Table)) {
			throw new DdlRiskInputException("Both inputs must be a Catalog, a Schema or a Table of the same kind: "
					+ expected.getClass().getSimpleName() + ", " + actual.getClass().getSimpleName());
		}
		final DiagnosticPolicy policy = options.policy();
		policy.validate(SchemaDriftRules.ALL);
		final DatabaseCondition condition = DdlRiskAnalyzer.resolveDatabase(expected, actual, options.databaseProduct(),
				options.databaseVersion(), "expected", "actual",
				"The drift match check compares a database with its own Schema; "
						+ "use the migration assessment for a migration between products.");
		final DriftDatabaseCondition database = new DriftDatabaseCondition(condition.product(),
				condition.beforeVersion(), condition.afterVersion(), condition.source());
		final EqualsHandler equalsHandler = options.equalsHandler() != null ? options.equalsHandler()
				: new DefaultSchemaEqualsHandler();
		final Walker walker = new Walker(equalsHandler, options.unsetExpectedMatches());
		if (expected instanceof Catalog catalog) {
			walker.catalog(catalog, (Catalog) actual);
		} else if (expected instanceof Schema schema) {
			walker.schema(schema, (Schema) actual);
		} else {
			final Table table = (Table) expected;
			walker.table(new Container(table.getCatalogName(), table.getSchemaName()), table, (Table) actual);
		}
		final Application application = policy.apply(walker.findings);
		final List<String> notes = new ArrayList<>(options.inputNotes());
		if (options.unsetExpectedMatches()) {
			notes.add(SchemaDriftCoverage.UNSET_EXPECTED_NOTE);
		}
		notes.add(SchemaDriftCoverage.SCOPE_NOTE);
		final SchemaDriftCoverage coverage = new SchemaDriftCoverage(SchemaDriftCoverage.CHECKED_OBJECT_TYPES,
				SchemaDriftCoverage.UNCHECKED_CATEGORIES, SchemaDriftCoverage.TEXT_WITHOUT_NORMALIZATION, notes);
		final int indeterminate = (int) walker.evaluations.stream()
				.filter(evaluation -> evaluation.outcome() == RuleOutcome.INDETERMINATE).count();
		final List<ConfigurationDiagnostic> diagnostics = application.diagnostics();
		final PolicyEvaluation policyResult = policy.evaluate(application.findings(), indeterminate, diagnostics);
		final SchemaDriftSummary summary = SchemaDriftSummary.of(walker.items, walker.evaluations,
				application.findings(), diagnostics);
		return new SchemaDriftResult(SchemaDriftRules.RULESET_ID, SchemaDriftRules.RULESET_VERSION,
				SchemaDriftRules.ALL, database, walker.items, walker.evaluations, application.findings(), diagnostics,
				coverage, summary, policy, policyResult);
	}

	// ---------------------------------------------------------------- property
	// classes

	/** Identity properties: the objects are already matched by them. */
	private static final Set<String> IDENTITY = names(SchemaProperties.NAME.getLabel(),
			SchemaProperties.CATALOG_NAME.getLabel(), SchemaProperties.SCHEMA_NAME.getLabel(),
			SchemaProperties.TABLE_NAME.getLabel());

	/** Product information is recorded in the database condition. */
	private static final Set<String> PRODUCT = names(SchemaProperties.PRODUCT_NAME.getLabel(),
			SchemaProperties.PRODUCT_MAJOR_VERSION.getLabel(), SchemaProperties.PRODUCT_MINOR_VERSION.getLabel(),
			SchemaProperties.PRODUCT_REVISION.getLabel());

	private static final Set<String> REMARKS = names(SchemaProperties.REMARKS.getLabel());

	private static final Set<String> COLUMN_DEFAULT = names(SchemaProperties.DEFAULT_VALUE.getLabel(),
			SchemaProperties.ON_UPDATE.getLabel());

	private static final Set<String> COLUMN_TEXT = names(SchemaProperties.DEFAULT_VALUE.getLabel(),
			SchemaProperties.ON_UPDATE.getLabel(), SchemaProperties.FORMULA.getLabel(),
			SchemaProperties.CHECK.getLabel());

	private static final Set<String> CONSTRAINT_TEXT = names(SchemaProperties.EXPRESSION.getLabel());

	private static final Set<String> CONSTRAINT_INFO = names(SchemaProperties.REMARKS.getLabel(),
			SchemaProperties.INDEX_NAME.getLabel());

	private static final Set<String> INDEX_TEXT = names(SchemaProperties.WHERE.getLabel());

	private static final Set<String> INDEX_INFO = names(SchemaProperties.REMARKS.getLabel(),
			SchemaProperties.TABLE_SPACE_NAME.getLabel(), SchemaProperties.COMPRESSION.getLabel(),
			SchemaProperties.COMPRESSION_TYPE.getLabel(), SchemaObjectProperties.PARTITIONING.getLabel());

	private static final Set<String> VIEW_TEXT = names(SchemaProperties.STATEMENT.getLabel(),
			SchemaProperties.DEFINITION.getLabel());

	/** View children are derived from the statement and not compared. */
	private static final Set<String> VIEW_IGNORED = names(SchemaObjectProperties.COLUMNS.getLabel(),
			SchemaObjectProperties.CONSTRAINTS.getLabel(), SchemaObjectProperties.INDEXES.getLabel(),
			SchemaObjectProperties.ROWS.getLabel());

	private static final Set<String> TABLE_CHILDREN = names(SchemaObjectProperties.COLUMNS.getLabel(),
			SchemaObjectProperties.CONSTRAINTS.getLabel(), SchemaObjectProperties.INDEXES.getLabel(),
			SchemaObjectProperties.ROWS.getLabel());

	private static final Set<String> TABLE_PARTITION = names(SchemaObjectProperties.PARTITIONING.getLabel(),
			SchemaObjectProperties.PARTITION_PARENT.getLabel());

	private static final Set<String> SCHEMA_CHECKED = names(SchemaObjectProperties.TABLES.getLabel(),
			SchemaObjectProperties.VIEWS.getLabel(), SchemaObjectProperties.MVIEWS.getLabel(),
			SchemaObjectProperties.SEQUENCES.getLabel());

	private static final Set<String> CATALOG_CHECKED = names(SchemaObjectProperties.SCHEMAS.getLabel());

	private static Set<String> names(final String... values) {
		final Set<String> set = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
		set.addAll(List.of(values));
		return set;
	}

	private static final String ALIGN_ACTION = "Align the database with the expected Schema, or update the expected "
			+ "Schema if the change is intended.";

	private static final String TEXT_NOTE = "The expression text differs. Without normalization by a database, "
			+ "sqlapp cannot tell a real change from the database rewriting the same expression.";

	/** Names of the catalog and schema that targets are reported under. */
	private record Container(String catalog, String schema) {
	}

	/** One differing property. */
	private record PropertyDifference(String property, String expected, String actual) {
		String describe() {
			return property + " expected " + expected + ", actual " + actual;
		}
	}

	/** Differences of one object, split by how they are judged. */
	private static final class Split {
		final Map<DiagnosticRule, List<PropertyDifference>> decided = new LinkedHashMap<>();
		final Map<DiagnosticRule, List<PropertyDifference>> text = new LinkedHashMap<>();

		void add(final DiagnosticRule rule, final boolean textOnly, final PropertyDifference difference) {
			(textOnly ? text : decided).computeIfAbsent(rule, key -> new ArrayList<>()).add(difference);
		}

		boolean isEmpty() {
			return decided.isEmpty() && text.isEmpty();
		}

		List<String> properties() {
			final List<String> result = new ArrayList<>();
			decided.values().forEach(list -> list.forEach(item -> result.add(item.property())));
			text.values().forEach(list -> list.forEach(item -> result.add(item.property())));
			return result;
		}
	}

	/** Classifies a changed property into a rule, or {@code null} to ignore it. */
	private interface Classifier {
		DiagnosticRule rule(String property);
	}

	// ---------------------------------------------------------------- walk

	private static final class Walker {
		final List<SchemaDriftItem> items = new ArrayList<>();
		final List<RuleEvaluation> evaluations = new ArrayList<>();
		final List<DiagnosticFinding> findings = new ArrayList<>();
		private final EqualsHandler equalsHandler;
		private final boolean unsetExpectedMatches;
		private int itemSequence;
		private int findingSequence;

		Walker(final EqualsHandler equalsHandler, final boolean unsetExpectedMatches) {
			this.equalsHandler = equalsHandler;
			this.unsetExpectedMatches = unsetExpectedMatches;
		}

		void catalog(final Catalog expected, final Catalog actual) {
			for (final Schema schema : expected.getSchemas()) {
				final Schema other = actual.getSchemas().get(schema.getName());
				final DiagnosticTarget target = new DiagnosticTarget(expected.getName(), schema.getName(), "SCHEMA",
						null, null);
				if (other == null) {
					missing(target, schema.getTables().size() + " table(s) in the expected schema");
				} else {
					schema(new Container(expected.getName(), schema.getName()), schema, other);
				}
			}
			for (final Schema schema : actual.getSchemas()) {
				if (expected.getSchemas().get(schema.getName()) == null) {
					extra(new DiagnosticTarget(expected.getName(), schema.getName(), "SCHEMA", null, null),
							schema.getTables().size() + " table(s) in the actual schema");
				}
			}
			outOfScopeDifferences(diff(expected, actual), CATALOG_CHECKED,
					new DiagnosticTarget(null, null, "CATALOG", null, expected.getName()), expected.getName(), null);
		}

		void schema(final Schema expected, final Schema actual) {
			schema(new Container(expected.getCatalogName(), expected.getName()), expected, actual);
		}

		private void schema(final Container container, final Schema expected, final Schema actual) {
			for (final Table table : expected.getTables()) {
				final Table other = actual.getTables().get(table.getName());
				if (other == null) {
					missing(tableTarget(container, "TABLE", table.getName()), table.getColumns().size() + " column(s)");
				} else {
					table(container, table, other);
				}
			}
			for (final Table table : actual.getTables()) {
				if (expected.getTables().get(table.getName()) != null) {
					continue;
				}
				final DiagnosticTarget target = tableTarget(container, "TABLE", table.getName());
				if (table.getPartitionParent() != null) {
					outOfScope(SchemaDriftItemKind.EXTRA, target, OutOfScopeReason.UNSUPPORTED_OBJECT_TYPE, List.of(),
							"Partition of " + table.getPartitionParent().getTableName()
									+ "; partitions are not checked.");
				} else {
					extra(target, table.getColumns().size() + " column(s)");
				}
			}
			for (final Table view : expected.getViews()) {
				view(container, "VIEW", view, actual.getViews().get(view.getName()));
			}
			for (final Table view : actual.getViews()) {
				if (expected.getViews().get(view.getName()) == null) {
					extra(tableTarget(container, "VIEW", view.getName()), null);
				}
			}
			for (final Table view : expected.getMviews()) {
				view(container, "MVIEW", view, actual.getMviews().get(view.getName()));
			}
			for (final Table view : actual.getMviews()) {
				if (expected.getMviews().get(view.getName()) == null) {
					extra(tableTarget(container, "MVIEW", view.getName()), null);
				}
			}
			for (final Sequence sequence : expected.getSequences()) {
				sequence(container, sequence, actual.getSequences().get(sequence.getName()));
			}
			for (final Sequence sequence : actual.getSequences()) {
				if (expected.getSequences().get(sequence.getName()) == null) {
					extra(tableTarget(container, "SEQUENCE", sequence.getName()), null);
				}
			}
			outOfScopeDifferences(diff(expected, actual), SCHEMA_CHECKED,
					new DiagnosticTarget(container.catalog(), container.schema(), "SCHEMA", null, null),
					container.catalog(), container.schema());
		}

		void table(final Container container, final Table expected, final Table actual) {
			final DiagnosticTarget target = tableTarget(container, "TABLE", expected.getName());
			final DbObjectDifference difference = diff(expected, actual);
			final Split split = new Split();
			final List<String> outOfScopeProperties = new ArrayList<>();
			for (final Map.Entry<String, Difference<?>> entry : difference.getChangedProperties().entrySet()) {
				final String property = entry.getKey();
				if (TABLE_CHILDREN.contains(property) || ignored(property, entry.getValue())) {
					continue;
				}
				if (TABLE_PARTITION.contains(property) || isObjectDifference(entry.getValue())) {
					outOfScopeProperties.add(property);
					continue;
				}
				split.add(SchemaDriftRules.OTHER_PROPERTY, false, property(property, entry.getValue()));
			}
			final List<String> expectedOrder = new ArrayList<>();
			for (final Column column : expected.getColumns()) {
				if (actual.getColumns().get(column.getName()) != null) {
					expectedOrder.add(column.getName());
				}
			}
			final List<String> actualOrder = new ArrayList<>();
			for (final Column column : actual.getColumns()) {
				if (expected.getColumns().get(column.getName()) != null) {
					actualOrder.add(column.getName());
				}
			}
			if (!expectedOrder.equals(actualOrder)) {
				split.add(SchemaDriftRules.OTHER_PROPERTY, false,
						new PropertyDifference("columnOrder", expectedOrder.toString(), actualOrder.toString()));
			}
			compared(target, null, split, List.of(SchemaDriftRules.OTHER_PROPERTY));
			if (!outOfScopeProperties.isEmpty()) {
				outOfScope(SchemaDriftItemKind.DIFFERENT, target, OutOfScopeReason.UNSUPPORTED_OBJECT_TYPE,
						outOfScopeProperties, "Partitions and other table parts are not checked.");
			}
			columns(container, expected, actual);
			constraints(container, expected, actual);
			indexes(container, expected, actual);
		}

		private void columns(final Container container, final Table expected, final Table actual) {
			for (final Column column : expected.getColumns()) {
				final DiagnosticTarget target = childTarget(container, "COLUMN", expected.getName(), column.getName());
				final Column other = actual.getColumns().get(column.getName());
				if (other == null) {
					missing(target, null);
					continue;
				}
				final Split split = split(diff(column, other), property -> {
					if (REMARKS.contains(property)) {
						return SchemaDriftRules.OTHER_PROPERTY;
					}
					return COLUMN_DEFAULT.contains(property) ? SchemaDriftRules.COLUMN_DEFAULT
							: SchemaDriftRules.COLUMN_DEFINITION;
				}, COLUMN_TEXT);
				compared(target, null, split, List.of(SchemaDriftRules.COLUMN_DEFINITION,
						SchemaDriftRules.COLUMN_DEFAULT, SchemaDriftRules.OTHER_PROPERTY));
			}
			for (final Column column : actual.getColumns()) {
				if (expected.getColumns().get(column.getName()) == null) {
					extra(childTarget(container, "COLUMN", expected.getName(), column.getName()), null);
				}
			}
		}

		private static final Classifier CONSTRAINT = property -> CONSTRAINT_INFO.contains(property)
				? SchemaDriftRules.OTHER_PROPERTY
				: SchemaDriftRules.CONSTRAINT_DEFINITION;

		private static final Classifier INDEX = property -> INDEX_INFO.contains(property)
				? SchemaDriftRules.OTHER_PROPERTY
				: SchemaDriftRules.INDEX_DEFINITION;

		private void constraints(final Container container, final Table expected, final Table actual) {
			final List<Constraint> unmatchedExpected = new ArrayList<>();
			for (final Constraint constraint : expected.getConstraints()) {
				final Constraint other = actual.getConstraints().get(constraint.getName());
				if (other == null || other.getClass() != constraint.getClass()) {
					unmatchedExpected.add(constraint);
					continue;
				}
				compared(constraintTarget(container, expected.getName(), constraint), null,
						split(diff(constraint, other), CONSTRAINT, CONSTRAINT_TEXT),
						List.of(SchemaDriftRules.CONSTRAINT_DEFINITION, SchemaDriftRules.OTHER_PROPERTY));
			}
			final List<Constraint> unmatchedActual = new ArrayList<>();
			for (final Constraint constraint : actual.getConstraints()) {
				final Constraint other = expected.getConstraints().get(constraint.getName());
				if (other == null || other.getClass() != constraint.getClass()) {
					unmatchedActual.add(constraint);
				}
			}
			pair(container, expected.getName(), unmatchedExpected, unmatchedActual, CONSTRAINT, CONSTRAINT_TEXT,
					constraint -> (Constraint) constraint.clone(),
					(table, constraint) -> constraintTarget(container, table, constraint));
		}

		private void indexes(final Container container, final Table expected, final Table actual) {
			final List<Index> unmatchedExpected = new ArrayList<>();
			for (final Index index : expected.getIndexes()) {
				final Index other = actual.getIndexes().get(index.getName());
				if (other == null) {
					unmatchedExpected.add(index);
					continue;
				}
				compared(childTarget(container, "INDEX", expected.getName(), index.getName()), null,
						split(diff(index, other), INDEX, INDEX_TEXT),
						List.of(SchemaDriftRules.INDEX_DEFINITION, SchemaDriftRules.OTHER_PROPERTY));
			}
			final List<Index> unmatchedActual = new ArrayList<>();
			for (final Index index : actual.getIndexes()) {
				if (expected.getIndexes().get(index.getName()) == null && !(unsetExpectedMatches
						&& expected.getConstraints().get(index.getName()) instanceof UniqueConstraint)) {
					// With unset expected values, the index that backs an expected
					// unique constraint or primary key of the same name is not extra.
					unmatchedActual.add(index);
				}
			}
			pair(container, expected.getName(), unmatchedExpected, unmatchedActual, INDEX, INDEX_TEXT, Index::clone,
					(table, index) -> childTarget(container, "INDEX", table, index.getName()));
		}

		private interface TargetFactory<T> {
			DiagnosticTarget target(String table, T object);
		}

		/**
		 * Pairs objects that differ only by name when exactly one candidate matches on
		 * each side; reports the rest as missing or extra.
		 */
		private <T extends DbObject<?>> void pair(final Container container, final String table, final List<T> expected,
				final List<T> actual, final Classifier classifier, final Set<String> text,
				final java.util.function.UnaryOperator<T> cloner, final TargetFactory<T> targets) {
			final boolean[][] same = new boolean[expected.size()][actual.size()];
			for (int i = 0; i < expected.size(); i++) {
				for (int j = 0; j < actual.size(); j++) {
					same[i][j] = sameDefinition(expected.get(i), cloner.apply(actual.get(j)), classifier, text);
				}
			}
			final boolean[] pairedActual = new boolean[actual.size()];
			for (int i = 0; i < expected.size(); i++) {
				final int j = single(same, i);
				if (j >= 0 && singleColumn(same, j) == i) {
					pairedActual[j] = true;
					final DiagnosticTarget target = targets.target(table, expected.get(i));
					final DiagnosticTarget actualTarget = targets.target(table, actual.get(j));
					final String itemId = item(SchemaDriftItemKind.NAME_DIFFERS, target, actualTarget,
							DiagnosticScope.IN_SCOPE, null, List.of(SchemaProperties.NAME.getLabel()), null);
					risk(SchemaDriftRules.NAME_DIFFERS, itemId, target,
							"The same definition exists under the name " + actualTarget.name() + ".",
							"Rename the object to the expected name, or update the expected Schema.",
							List.of(new PropertyDifference(SchemaProperties.NAME.getLabel(), target.name(),
									actualTarget.name())));
				} else {
					missing(targets.target(table, expected.get(i)), null);
				}
			}
			for (int j = 0; j < actual.size(); j++) {
				if (!pairedActual[j]) {
					extra(targets.target(table, actual.get(j)), null);
				}
			}
		}

		private static int single(final boolean[][] same, final int row) {
			int found = -1;
			for (int j = 0; j < same[row].length; j++) {
				if (same[row][j]) {
					if (found >= 0) {
						return -1;
					}
					found = j;
				}
			}
			return found;
		}

		private static int singleColumn(final boolean[][] same, final int column) {
			int found = -1;
			for (int i = 0; i < same.length; i++) {
				if (same[i][column]) {
					if (found >= 0) {
						return -1;
					}
					found = i;
				}
			}
			return found;
		}

		@SuppressWarnings("unchecked")
		private boolean sameDefinition(final DbObject<?> expected, final DbObject<?> copy, final Classifier classifier,
				final Set<String> text) {
			if (expected.getClass() != copy.getClass()) {
				return false;
			}
			((NameProperty<Object>) copy).setName(((NameProperty<?>) expected).getName());
			final Split split = split(diff(expected, copy), classifier, text);
			split.decided.remove(SchemaDriftRules.OTHER_PROPERTY);
			return split.isEmpty();
		}

		private void view(final Container container, final String type, final Table expected, final Table actual) {
			final DiagnosticTarget target = tableTarget(container, type, expected.getName());
			if (actual == null) {
				missing(target, null);
				return;
			}
			final DbObjectDifference difference = diff(expected, actual);
			final Split split = new Split();
			for (final Map.Entry<String, Difference<?>> entry : difference.getChangedProperties().entrySet()) {
				final String property = entry.getKey();
				if (VIEW_IGNORED.contains(property) || TABLE_PARTITION.contains(property)
						|| ignored(property, entry.getValue()) || isObjectDifference(entry.getValue())) {
					continue;
				}
				final DiagnosticRule rule = REMARKS.contains(property) ? SchemaDriftRules.OTHER_PROPERTY
						: SchemaDriftRules.VIEW_DEFINITION;
				addProperty(split, rule, VIEW_TEXT, property, entry.getValue());
			}
			compared(target, null, split, List.of(SchemaDriftRules.VIEW_DEFINITION, SchemaDriftRules.OTHER_PROPERTY));
		}

		private void sequence(final Container container, final Sequence expected, final Sequence actual) {
			final DiagnosticTarget target = tableTarget(container, "SEQUENCE", expected.getName());
			if (actual == null) {
				missing(target, null);
				return;
			}
			final Split split = split(diff(expected, actual),
					property -> REMARKS.contains(property) ? SchemaDriftRules.OTHER_PROPERTY
							: SchemaDriftRules.SEQUENCE_DEFINITION,
					Set.of());
			compared(target, null, split,
					List.of(SchemaDriftRules.SEQUENCE_DEFINITION, SchemaDriftRules.OTHER_PROPERTY));
		}

		/** Records differences of the unchecked parts of a catalog or schema. */
		private void outOfScopeDifferences(final DbObjectDifference difference, final Set<String> checked,
				final DiagnosticTarget containerTarget, final String catalog, final String schema) {
			final List<String> scalars = new ArrayList<>();
			for (final Map.Entry<String, Difference<?>> entry : difference.getChangedProperties().entrySet()) {
				final String property = entry.getKey();
				if (checked.contains(property) || PRODUCT.contains(property) || ignored(property, entry.getValue())) {
					continue;
				}
				final List<DbObjectDifference> children = new ArrayList<>();
				if (entry.getValue() instanceof DbObjectDifferenceCollection collection) {
					collection.getList().stream().filter(child -> child.getState().isChanged()).forEach(children::add);
				} else if (entry.getValue() instanceof DbObjectDifference child) {
					children.add(child);
				} else {
					scalars.add(property);
					continue;
				}
				for (final DbObjectDifference child : children) {
					final Object object = child.getOriginal() != null ? child.getOriginal() : child.getTarget();
					final SchemaDriftItemKind kind = child.getState() == State.Deleted ? SchemaDriftItemKind.MISSING
							: child.getState() == State.Added ? SchemaDriftItemKind.EXTRA
									: SchemaDriftItemKind.DIFFERENT;
					final String parent = object instanceof com.sqlapp.data.schemas.properties.TableNameProperty<?> value
							? value.getTableName()
							: null;
					final String name = object instanceof NameProperty<?> value ? value.getName() : null;
					outOfScope(kind, new DiagnosticTarget(catalog, schema, typeName(object), parent, name),
							OutOfScopeReason.UNSUPPORTED_OBJECT_TYPE, List.of(),
							"This object type is not checked by the drift match check.");
				}
			}
			if (!scalars.isEmpty()) {
				outOfScope(SchemaDriftItemKind.DIFFERENT, containerTarget, OutOfScopeReason.NO_APPLICABLE_RULE, scalars,
						null);
			}
		}

		// ------------------------------------------------------------ comparison

		private DbObjectDifference diff(final DbObject<?> expected, final DbObject<?> actual) {
			@SuppressWarnings({ "rawtypes", "unchecked" })
			final DbObjectDifference difference = ((DbObject) expected).diff((DbObject) actual, equalsHandler);
			return difference;
		}

		private Split split(final DbObjectDifference difference, final Classifier classifier, final Set<String> text) {
			final Split split = new Split();
			for (final Map.Entry<String, Difference<?>> entry : difference.getChangedProperties().entrySet()) {
				final String property = entry.getKey();
				if (ignored(property, entry.getValue())) {
					continue;
				}
				final DiagnosticRule rule = classifier.rule(property);
				if (rule != null) {
					addProperty(split, rule, text, property, entry.getValue());
				}
			}
			return split;
		}

		private static void addProperty(final Split split, final DiagnosticRule rule, final Set<String> text,
				final String property, final Difference<?> difference) {
			final Object expected = difference.getOriginal();
			final Object actual = difference.getTarget();
			final String left = text.contains(property) ? text(expected) : null;
			final String right = text.contains(property) ? text(actual) : null;
			if (left != null && right != null) {
				if (DriftExpressions.sameText(left, right)) {
					return;
				}
				split.add(rule, true, new PropertyDifference(property, render(left), render(right)));
				return;
			}
			split.add(rule, false, property(property, difference));
		}

		/**
		 * Text of an expression value: a string, or the lines of a statement joined by
		 * line breaks. Returns {@code null} for any other value.
		 */
		private static String text(final Object value) {
			if (value instanceof String string) {
				return string;
			}
			if (value instanceof Collection<?> lines && !lines.isEmpty()
					&& lines.stream().allMatch(String.class::isInstance)) {
				return String.join("\n", lines.stream().map(String.class::cast).toList());
			}
			return null;
		}

		/**
		 * Identity properties are ignored, and so are qualifying catalog or schema
		 * names that the expected input leaves unset.
		 */
		private boolean ignored(final String property, final Difference<?> difference) {
			if (IDENTITY.contains(property)) {
				return true;
			}
			if (unsetExpectedMatches && onlyUnsetExpected(difference)) {
				// The expected Schema leaves the property to the database default.
				return true;
			}
			final String lower = property.toLowerCase(java.util.Locale.ROOT);
			return (lower.endsWith("catalogname") || lower.endsWith("schemaname")) && difference.getOriginal() == null
					&& !(difference instanceof DbObjectDifference)
					&& !(difference instanceof DbObjectDifferenceCollection);
		}

		/**
		 * Whether a difference consists only of values that the expected side leaves
		 * unset (null, or an empty collection or map), also inside the modified
		 * children of an object or collection.
		 */
		private static boolean onlyUnsetExpected(final Difference<?> difference) {
			if (difference instanceof DbObjectDifferenceCollection collection) {
				for (final DbObjectDifference child : collection.getList()) {
					if (child.getState().isChanged() && !onlyUnsetExpected(child)) {
						return false;
					}
				}
				return true;
			}
			if (difference instanceof DbObjectDifference object) {
				if (object.getState() != com.sqlapp.data.schemas.State.Modified) {
					return !object.getState().isChanged();
				}
				for (final Difference<?> child : object.getChangedProperties().values()) {
					if (!onlyUnsetExpected(child)) {
						return false;
					}
				}
				return true;
			}
			final Object expected = difference.getOriginal();
			return expected == null || expected instanceof Collection<?> c && c.isEmpty()
					|| expected instanceof Map<?, ?> m && m.isEmpty();
		}

		private static boolean isObjectDifference(final Difference<?> difference) {
			return difference instanceof DbObjectDifference || difference instanceof DbObjectDifferenceCollection;
		}

		private static PropertyDifference property(final String property, final Difference<?> difference) {
			return new PropertyDifference(property, render(difference.getOriginal()), render(difference.getTarget()));
		}

		private static String render(final Object value) {
			if (value == null) {
				return "(none)";
			}
			String text;
			if (value instanceof Collection<?> collection) {
				final List<String> parts = new ArrayList<>();
				for (final Object element : collection) {
					parts.add(element instanceof NameProperty<?> named ? String.valueOf(named.getName())
							: String.valueOf(element));
				}
				text = parts.toString();
			} else if (value instanceof NameProperty<?> named) {
				text = String.valueOf(named.getName());
			} else {
				text = value.toString();
			}
			return text.length() > 200 ? text.substring(0, 200) + "..." : text;
		}

		// ------------------------------------------------------------ recording

		private void compared(final DiagnosticTarget target, final DiagnosticTarget actualTarget, final Split split,
				final List<DiagnosticRule> rules) {
			final SchemaDriftItemKind kind = split.isEmpty() ? SchemaDriftItemKind.MATCHED
					: SchemaDriftItemKind.DIFFERENT;
			final String itemId = item(kind, target, actualTarget, DiagnosticScope.IN_SCOPE, null, split.properties(),
					null);
			for (final DiagnosticRule rule : rules) {
				final List<PropertyDifference> decided = split.decided.getOrDefault(rule, List.of());
				final List<PropertyDifference> text = split.text.getOrDefault(rule, List.of());
				final String textNote = text.isEmpty() ? null
						: TEXT_NOTE + " " + String.join("; ", text.stream().map(PropertyDifference::describe).toList());
				if (!decided.isEmpty()) {
					final List<PropertyDifference> all = new ArrayList<>(decided);
					all.addAll(text);
					risk(rule, itemId, target, rule.title() + ": "
							+ String.join("; ", decided.stream().map(PropertyDifference::describe).toList()) + ".",
							ALIGN_ACTION, all, textNote);
				} else if (!text.isEmpty()) {
					evaluations.add(new RuleEvaluation(rule.id(), rule.version(), itemId, RuleOutcome.INDETERMINATE,
							EvidenceMethod.STATIC_SCHEMA, List.of(), textNote));
				} else {
					evaluations.add(new RuleEvaluation(rule.id(), rule.version(), itemId, RuleOutcome.NO_RISK_DETECTED,
							EvidenceMethod.STATIC_SCHEMA, List.of(), null));
				}
			}
		}

		private void missing(final DiagnosticTarget target, final String note) {
			final String itemId = item(SchemaDriftItemKind.MISSING, target, null, DiagnosticScope.IN_SCOPE, null,
					List.of(), note);
			risk(SchemaDriftRules.MISSING_OBJECT, itemId, target,
					"The expected " + target.displayName() + " does not exist in the actual database.",
					"Create the object in the database, or remove it from the expected Schema if it was dropped on "
							+ "purpose.",
					List.of());
		}

		private void extra(final DiagnosticTarget target, final String note) {
			final String itemId = item(SchemaDriftItemKind.EXTRA, target, null, DiagnosticScope.IN_SCOPE, null,
					List.of(), note);
			risk(SchemaDriftRules.EXTRA_OBJECT, itemId, target,
					"The actual database has " + target.displayName() + ", which the expected Schema does not have.",
					"Drop the object, add it to the expected Schema, or suppress the finding with a reason.",
					List.of());
		}

		private void outOfScope(final SchemaDriftItemKind kind, final DiagnosticTarget target,
				final OutOfScopeReason reason, final List<String> properties, final String note) {
			item(kind, target, null, DiagnosticScope.OUT_OF_SCOPE, reason, properties, note);
		}

		private String item(final SchemaDriftItemKind kind, final DiagnosticTarget target,
				final DiagnosticTarget actualTarget, final DiagnosticScope scope, final OutOfScopeReason reason,
				final List<String> properties, final String note) {
			final String itemId = "I" + (++itemSequence);
			items.add(new SchemaDriftItem(itemId, kind, target, actualTarget, scope, reason, properties, note));
			return itemId;
		}

		private void risk(final DiagnosticRule rule, final String itemId, final DiagnosticTarget target,
				final String reason, final String action, final List<PropertyDifference> differences) {
			risk(rule, itemId, target, reason, action, differences, null);
		}

		private void risk(final DiagnosticRule rule, final String itemId, final DiagnosticTarget target,
				final String reason, final String action, final List<PropertyDifference> differences,
				final String note) {
			final String findingId = "F" + (++findingSequence);
			final Map<String, String> provenance = new LinkedHashMap<>();
			for (final PropertyDifference difference : differences) {
				provenance.put("expected." + difference.property(), difference.expected());
				provenance.put("actual." + difference.property(), difference.actual());
			}
			findings.add(new DiagnosticFinding(findingId, rule.id(), itemId, target, rule.defaultSeverity(),
					rule.defaultSeverity(), EvidenceMethod.STATIC_SCHEMA, reason, action, null, false, List.of(),
					VerificationStatus.NOT_PERFORMED, null, provenance));
			evaluations.add(new RuleEvaluation(rule.id(), rule.version(), itemId, RuleOutcome.RISK_DETECTED,
					EvidenceMethod.STATIC_SCHEMA, List.of(findingId), note));
		}
	}

	// ---------------------------------------------------------------- targets

	private static DiagnosticTarget tableTarget(final Container container, final String type, final String name) {
		return new DiagnosticTarget(container.catalog(), container.schema(), type, null, name);
	}

	private static DiagnosticTarget childTarget(final Container container, final String type, final String table,
			final String name) {
		return new DiagnosticTarget(container.catalog(), container.schema(), type, table, name);
	}

	private static DiagnosticTarget constraintTarget(final Container container, final String table,
			final Constraint constraint) {
		final String type;
		if (constraint instanceof UniqueConstraint unique) {
			type = unique.isPrimaryKey() ? "PRIMARY_KEY" : "UNIQUE_CONSTRAINT";
		} else if (constraint instanceof ForeignKeyConstraint) {
			type = "FOREIGN_KEY";
		} else if (constraint instanceof CheckConstraint) {
			type = "CHECK_CONSTRAINT";
		} else if (constraint instanceof ExcludeConstraint) {
			type = "EXCLUDE_CONSTRAINT";
		} else {
			type = "CONSTRAINT";
		}
		return childTarget(container, type, table, constraint.getName());
	}

	private static String typeName(final Object object) {
		final StringBuilder builder = new StringBuilder();
		final String simple = object.getClass().getSimpleName();
		for (int i = 0; i < simple.length(); i++) {
			final char c = simple.charAt(i);
			if (i > 0 && Character.isUpperCase(c)) {
				builder.append('_');
			}
			builder.append(Character.toUpperCase(c));
		}
		return builder.toString();
	}
}
