package com.sqlapp.data.db.dialect.defaultvalue;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.datatype.MetaType;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.MigrationDiagnostic;
import com.sqlapp.data.db.dialect.MigrationDiagnostic.Severity;
import com.sqlapp.data.db.dialect.defaultvalue.TemporalSemantics.EvaluationPoint;
import com.sqlapp.data.db.dialect.defaultvalue.TemporalSemantics.TemporalKind;
import com.sqlapp.data.db.dialect.defaultvalue.TemporalSemantics.TimeBasis;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.util.CommonUtils;

/**
 * Converts a column default expression from a source dialect to a target
 * dialect.
 * <p>
 * The same product retains the source expression. Between products, basic
 * literals and recognized current date/time expressions are translated to the
 * target dialect's recommended expression, including approximate translations
 * whose semantic differences are reported. Unrecognized expressions are not
 * guessed: the target default is omitted and the result requires action.
 * </p>
 */
public final class DefaultValueMigration {

	private DefaultValueMigration() {
	}

	/** What happened to a default. */
	public enum Outcome {
		/** The source has no default. */
		NO_DEFAULT,
		/** The source expression is retained. */
		PRESERVED,
		/** Translated without known semantic differences. */
		CONVERTED_EXACT,
		/** Translated with reported semantic differences. */
		CONVERTED_APPROXIMATE,
		/** Replaced by an explicit column override. */
		REPLACED,
		/** Removed by an explicit column override. */
		REMOVED,
		/** Rewritten by a job-level expression or function mapping. */
		MAPPED,
		/**
		 * The default is the column's identity generator, which the target column keeps
		 * as an identity.
		 */
		GENERATOR,
		/** Not converted; the target default is omitted until corrected. */
		REQUIRES_ACTION
	}

	/** Semantic difference between the source and target default. */
	public enum Difference {
		/** Different time zone or clock. */
		TIME_BASIS(Severity.WARNING),
		/** Evaluated at a different point (transaction, statement or call). */
		EVALUATION_POINT(Severity.WARNING),
		/** Fewer fractional second digits. */
		PRECISION(Severity.INFO),
		/** Semantics of the source or target are not fully known. */
		UNKNOWN_SEMANTICS(Severity.WARNING),
		/** The target column stores no time of day. */
		COLUMN_TIME_REMOVED(Severity.WARNING),
		/** The target column stores no date. */
		COLUMN_DATE_REMOVED(Severity.WARNING),
		/** The target column stores no time zone offset. */
		COLUMN_TIME_ZONE_REMOVED(Severity.WARNING),
		/** The target column adds a time zone the source value did not have. */
		COLUMN_TIME_ZONE_ADDED(Severity.WARNING),
		/**
		 * A generated UUID uses another generation method (random, time-based,
		 * time-ordered).
		 */
		UUID_VERSION(Severity.WARNING),
		/** Text of a generated UUID has other letter case. */
		UUID_TEXT_CASE(Severity.INFO),
		/**
		 * Text of a generated UUID changes between 36 characters with hyphens and 32
		 * hexadecimal digits.
		 */
		UUID_TEXT_FORMAT(Severity.WARNING),
		/**
		 * A function or operator inside an expression behaves differently in some
		 * cases, such as NULL operands of concatenation or trailing spaces.
		 */
		FUNCTION_SEMANTICS(Severity.WARNING);

		private final Severity severity;

		Difference(final Severity severity) {
			this.severity = severity;
		}

		/** Default severity of the difference. */
		public Severity getSeverity() {
			return severity;
		}

		/**
		 * Whether the difference comes from translating the expression rather than from
		 * the column type.
		 */
		public boolean isTranslation() {
			return this == TIME_BASIS || this == EVALUATION_POINT || this == PRECISION || this == UNKNOWN_SEMANTICS
					|| this == UUID_VERSION || this == UUID_TEXT_CASE || this == UUID_TEXT_FORMAT
					|| this == FUNCTION_SEMANTICS;
		}
	}

	/** How far the result has been checked. */
	public enum Verification {
		/**
		 * Not checked; for example retained expressions whose dependencies are unknown.
		 */
		UNCHECKED,
		/**
		 * Recognized and checked against the target dialect's rules, without a
		 * database.
		 */
		STATICALLY_CHECKED
	}

	/**
	 * Conversion options.
	 *
	 * @param strict         whether differences are reported as unresolved unless
	 *                       {@code severities} says otherwise
	 * @param mappings       expression and function mappings applied before
	 *                       automatic conversion when the products differ; the
	 *                       first match wins
	 * @param severities     severity per difference, taking precedence over
	 *                       {@code strict} and the default severity. A difference
	 *                       reported as {@link Severity#UNRESOLVED} leaves the
	 *                       DEFAULT unconverted.
	 * @param sequenceSchema target schema of sequences referenced by defaults, or
	 *                       {@code null} to keep the source schema
	 */
	public record Options(boolean strict, List<Mapping> mappings, java.util.Map<Difference, Severity> severities,
			String sequenceSchema) {
		/** Ordinary migration: approximate translations proceed with warnings. */
		public static final Options DEFAULT = new Options(false);
		/** Approximate translations are reported as unresolved. */
		public static final Options STRICT = new Options(true);

		public Options {
			mappings = mappings == null ? List.of() : List.copyOf(mappings);
			severities = severities == null ? java.util.Map.of() : java.util.Map.copyOf(severities);
		}

		/** Options without mappings or severities. */
		public Options(final boolean strict) {
			this(strict, List.of(), null, null);
		}

		/** Options without severities. */
		public Options(final boolean strict, final List<Mapping> mappings) {
			this(strict, mappings, null, null);
		}

		/** Returns a copy with the given mappings. */
		public Options withMappings(final List<Mapping> mappings) {
			return new Options(strict, mappings, severities, sequenceSchema);
		}

		/** Options without a sequence schema. */
		public Options(final boolean strict, final List<Mapping> mappings,
				final java.util.Map<Difference, Severity> severities) {
			this(strict, mappings, severities, null);
		}

		/** Returns a copy with the given severities. */
		public Options withSeverities(final java.util.Map<Difference, Severity> severities) {
			return new Options(strict, mappings, severities, sequenceSchema);
		}

		/** Returns a copy whose sequence references use the given target schema. */
		public Options withSequenceSchema(final String sequenceSchema) {
			return new Options(strict, mappings, severities, sequenceSchema);
		}

		/** Effective severity of a difference. */
		public Severity severity(final Difference difference) {
			final Severity severity = severities.get(difference);
			if (severity != null) {
				return severity;
			}
			return strict ? Severity.UNRESOLVED : difference.getSeverity();
		}
	}

	/**
	 * A user-declared rewrite for defaults the automatic conversion cannot or
	 * should not handle, such as user-defined functions. It applies to every column
	 * whose DEFAULT matches and takes precedence over automatic conversion, but not
	 * over a column {@link Override} or same-product preservation. The result is
	 * not verified against the target.
	 */
	public sealed interface Mapping {
		/**
		 * Returns the target DEFAULT when this mapping applies to the source DEFAULT,
		 * or {@code null}.
		 */
		String apply(String sql, List<DefaultExpressionTokens.Token> tokens);

		/** Description for the report. */
		String describe();

		/**
		 * Replaces a whole DEFAULT that consists of the same tokens as {@code source},
		 * ignoring whitespace, comments, enclosing parentheses and the case of regular
		 * identifiers.
		 *
		 * @param source source DEFAULT as the source product writes it
		 * @param target target DEFAULT SQL
		 */
		record Expression(String source, String target) implements Mapping {
			public Expression {
				if (CommonUtils.isEmpty(source) || source.isBlank() || CommonUtils.isEmpty(target)
						|| target.isBlank()) {
					throw new IllegalArgumentException("Expression mappings require source and target SQL.");
				}
				final List<DefaultExpressionTokens.Token> tokens = DefaultExpressionTokens.tokenize(source);
				if (tokens == null || DefaultExpressionTokens.unwrap(tokens).isEmpty()) {
					throw new IllegalArgumentException("Expression mapping source cannot be read: " + source);
				}
			}

			@java.lang.Override
			public String apply(final String sql, final List<DefaultExpressionTokens.Token> tokens) {
				return DefaultExpressionTokens.sameTokens(tokens, DefaultExpressionTokens.tokenize(source)) ? target
						: null;
			}

			@java.lang.Override
			public String describe() {
				return "expression mapping " + source + " -> " + target;
			}
		}

		/**
		 * Renames a function when the whole DEFAULT is one call of it; the arguments
		 * are copied unchanged. An unqualified {@code source} matches the function in
		 * any schema; a qualified one requires the same trailing qualifiers. Names
		 * compare without case.
		 *
		 * @param source source function name, optionally qualified, such as
		 *               {@code dbo.next_code}
		 * @param target target function name, optionally qualified
		 */
		record Function(String source, String target) implements Mapping {
			public Function {
				if (names(source) == null || names(target) == null) {
					throw new IllegalArgumentException(
							"Function mappings require source and target function names such as dbo.next_code: "
									+ source + " -> " + target);
				}
			}

			@java.lang.Override
			public String apply(final String sql, final List<DefaultExpressionTokens.Token> raw) {
				final List<DefaultExpressionTokens.Token> tokens = DefaultExpressionTokens.unwrap(raw);
				int open = -1;
				for (int i = 0; i < tokens.size(); i++) {
					if (tokens.get(i).isSymbol("(")) {
						open = i;
						break;
					}
				}
				if (open < 1 || DefaultExpressionTokens.closingIndex(tokens, open) != tokens.size() - 1) {
					return null;
				}
				final List<String> call = names(tokens.subList(0, open));
				final List<String> wanted = names(source);
				if (call == null || call.size() < wanted.size()
						|| !call.subList(call.size() - wanted.size(), call.size()).equals(wanted)) {
					return null;
				}
				return target + sql.substring(tokens.get(open).start(), tokens.getLast().end());
			}

			@java.lang.Override
			public String describe() {
				return "function mapping " + source + " -> " + target;
			}

			/**
			 * Whether a call of the name parts is this function.
			 *
			 * @param call lower-case name parts of the call, such as {@code [dbo, f]}
			 */
			boolean matches(final List<String> call) {
				final List<String> wanted = names(source);
				return call.size() >= wanted.size()
						&& call.subList(call.size() - wanted.size(), call.size()).equals(wanted);
			}

			private static List<String> names(final String name) {
				if (CommonUtils.isEmpty(name) || name.isBlank()) {
					return null;
				}
				final List<DefaultExpressionTokens.Token> tokens = DefaultExpressionTokens.tokenize(name);
				return tokens == null ? null : names(tokens);
			}

			/** Lower-case name parts of {@code a.b.c}, or {@code null}. */
			private static List<String> names(final List<DefaultExpressionTokens.Token> tokens) {
				if (tokens.isEmpty() || tokens.size() % 2 == 0) {
					return null;
				}
				final List<String> names = new ArrayList<>();
				for (int i = 0; i < tokens.size(); i++) {
					final DefaultExpressionTokens.Token token = tokens.get(i);
					if (i % 2 == 1) {
						if (!token.isSymbol(".")) {
							return null;
						}
					} else if (token.type() == DefaultExpressionTokens.Type.IDENTIFIER
							|| token.type() == DefaultExpressionTokens.Type.QUOTED_IDENTIFIER) {
						names.add(token.text().toLowerCase(java.util.Locale.ROOT));
					} else {
						return null;
					}
				}
				return names;
			}
		}
	}

	/** An explicit per-column decision that takes precedence over conversion. */
	public sealed interface Override {
		/** Use the given target SQL as the default. */
		record Replace(String sql) implements Override {
			public Replace {
				if (CommonUtils.isEmpty(sql) || sql.isBlank()) {
					throw new IllegalArgumentException(
							"Replacement default SQL must not be blank. Use Remove to omit the default.");
				}
			}
		}

		/** Omit the default in the target. */
		record Remove() implements Override {
		}
	}

	/**
	 * Result of converting one default.
	 *
	 * @param outcome             what happened
	 * @param sourceExpression    source default, or {@code null}
	 * @param targetExpression    target default to use, or {@code null} to omit it
	 * @param rule                identifier of the rule that produced the result
	 * @param differences         semantic differences between source and target
	 * @param verification        how far the result has been checked
	 * @param diagnostics         findings for the report
	 * @param candidateExpression translation that was found but not applied because
	 *                            a difference is unresolved, or {@code null}
	 */
	public record Result(Outcome outcome, String sourceExpression, String targetExpression, String rule,
			List<Difference> differences, Verification verification, List<MigrationDiagnostic> diagnostics,
			String candidateExpression) {
		/** A result without a withheld candidate. */
		public Result(final Outcome outcome, final String sourceExpression, final String targetExpression,
				final String rule, final List<Difference> differences, final Verification verification,
				final List<MigrationDiagnostic> diagnostics) {
			this(outcome, sourceExpression, targetExpression, rule, differences, verification, diagnostics, null);
		}

		public Result {
			Objects.requireNonNull(outcome, "outcome");
			Objects.requireNonNull(rule, "rule");
			Objects.requireNonNull(verification, "verification");
			differences = List.copyOf(differences);
			diagnostics = List.copyOf(diagnostics);
		}

		/** Whether a finding blocks completion. */
		public boolean isBlocking() {
			return diagnostics.stream().anyMatch(MigrationDiagnostic::isBlocking);
		}
	}

	/**
	 * Converts the default of a source column for a target column.
	 *
	 * @param source        source column with its default as read by the source
	 *                      dialect
	 * @param sourceDialect source dialect, or {@code null} when it cannot be
	 *                      resolved
	 * @param target        target column after type conversion; it is not modified
	 * @param targetDialect target dialect
	 * @param options       conversion options
	 * @param override      explicit decision for this column, or {@code null}
	 * @return conversion result
	 */
	public static Result convert(final Column source, final Dialect sourceDialect, final Column target,
			final Dialect targetDialect, final Options options, final Override override) {
		return withheld(convertUnchecked(source, sourceDialect, target, targetDialect, options, override),
				source.getName());
	}

	/**
	 * A conversion with an unresolved difference keeps no target DEFAULT; the
	 * rejected candidate stays in the report.
	 */
	private static Result withheld(final Result result, final String name) {
		if ((result.outcome() != Outcome.CONVERTED_EXACT && result.outcome() != Outcome.CONVERTED_APPROXIMATE)
				|| !result.isBlocking()) {
			return result;
		}
		final List<MigrationDiagnostic> diagnostics = new ArrayList<>(result.diagnostics());
		diagnostics.add(new MigrationDiagnostic(Severity.UNRESOLVED, "DEFAULT_CANDIDATE_WITHHELD",
				"Column " + name + ": candidate DEFAULT " + result.targetExpression()
						+ " is not applied because a difference is unresolved under the conversion options."));
		return new Result(Outcome.REQUIRES_ACTION, result.sourceExpression(), null, result.rule(), result.differences(),
				result.verification(), diagnostics, result.targetExpression());
	}

	private static Result convertUnchecked(final Column source, final Dialect sourceDialect, final Column target,
			final Dialect targetDialect, final Options options, final Override override) {
		Objects.requireNonNull(source, "source");
		Objects.requireNonNull(target, "target");
		Objects.requireNonNull(targetDialect, "targetDialect");
		final Options effective = options == null ? Options.DEFAULT : options;
		final String sql = source.getDefaultValue();
		final String name = source.getName();
		if (override instanceof Override.Replace replace) {
			return new Result(Outcome.REPLACED, sql, replace.sql(), "column-override", List.of(),
					Verification.UNCHECKED, List.of(new MigrationDiagnostic(Severity.INFO, "DEFAULT_REPLACED",
							"Column " + name + ": DEFAULT replaced by an explicit override.")));
		}
		if (override instanceof Override.Remove) {
			return new Result(Outcome.REMOVED, sql, null, "column-override", List.of(), Verification.UNCHECKED,
					List.of(new MigrationDiagnostic(Severity.INFO, "DEFAULT_REMOVED",
							"Column " + name + ": DEFAULT removed by an explicit override"
									+ (CommonUtils.isEmpty(sql) ? "." : "; source DEFAULT was " + sql + "."))));
		}
		if (CommonUtils.isEmpty(sql) || sql.isBlank()) {
			return new Result(Outcome.NO_DEFAULT, sql, null, "none", List.of(), Verification.STATICALLY_CHECKED,
					List.of());
		}
		final DefaultExpressionSupport targetSupport = targetDialect.getDefaultExpressionSupport();
		final DefaultExpressionSupport sourceSupport = sourceDialect == null ? null
				: sourceDialect.getDefaultExpressionSupport();
		final DefaultExpression parsed = sourceSupport == null ? null : sourceSupport.parse(sql, source);
		final boolean preserve = sourceSupport != null && targetSupport.canPreserve(sourceDialect, sql, parsed)
				&& !(parsed instanceof DefaultExpression.SequenceNextValue sequence
						&& effective.sequenceSchema() != null && sequence.schema() != null
						&& !effective.sequenceSchema().equals(sequence.schema()));
		if (!preserve) {
			final Result mapped = mapped(sql, name, effective.mappings());
			if (mapped != null) {
				return mapped;
			}
		}
		if (sourceDialect == null) {
			return requiresAction(sql, "source-dialect", "SOURCE_DIALECT_UNKNOWN", "Column " + name
					+ ": source dialect is unknown; DEFAULT " + sql + " is not converted. Specify the source dialect.");
		}
		if (preserve) {
			if (parsed instanceof DefaultExpression.Unrecognized) {
				return new Result(Outcome.PRESERVED, sql, sql, "same-product", List.of(), Verification.UNCHECKED,
						List.of(new MigrationDiagnostic(Severity.INFO, "DEFAULT_PRESERVED_UNCHECKED", "Column " + name
								+ ": DEFAULT " + sql
								+ " is retained; referenced objects and target capabilities are not verified.")));
			}
			return new Result(Outcome.PRESERVED, sql, sql, "same-product", List.of(), Verification.STATICALLY_CHECKED,
					List.of());
		}
		if (sourceSupport.isGeneratorDefault(sql, source)) {
			if (source.isIdentity() && target.isIdentity()) {
				return new Result(Outcome.GENERATOR, sql, null, "generator", List.of(), Verification.STATICALLY_CHECKED,
						List.of(new MigrationDiagnostic(Severity.INFO, "DEFAULT_GENERATOR",
								"Column " + name + ": DEFAULT " + sql
										+ " is the column's identity generator; the target column uses its "
										+ "identity instead. Restore the next value after loading explicit values.")));
			}
			return requiresAction(sql, "generator", "GENERATOR_DEFAULT", "Column " + name + ": DEFAULT " + sql
					+ " belongs to the column's identity/sequence generator; generator conversion is handled separately.");
		}
		return switch (parsed) {
		case DefaultExpression.NullValue nullValue -> exact(sql, "NULL", "literal-null");
		case DefaultExpression.StringLiteral string -> string(sql, string, source, target, targetSupport);
		case DefaultExpression.NumericLiteral number -> numeric(sql, number, source, target, targetSupport);
		case DefaultExpression.BooleanLiteral bool -> bool(sql, bool.value(), source, target, targetSupport);
		case DefaultExpression.BitStringLiteral bits -> bits(sql, bits.bits(), source, target, targetSupport);
		case DefaultExpression.CurrentTime time ->
			temporal(sql, time.semantics(), source, sourceSupport, target, targetSupport, targetDialect, effective);
		case DefaultExpression.SequenceNextValue sequence ->
			sequence(sql, sequence, name, targetSupport, targetDialect, effective);
		case DefaultExpression.GeneratedUuid uuid ->
			uuid(sql, uuid.semantics(), source, sourceSupport, target, targetSupport, targetDialect, effective);
		case DefaultExpression.Unrecognized unrecognized ->
			compound(sql, source, sourceSupport, target, targetSupport, targetDialect, effective);
		};
	}

	/**
	 * Converts a DEFAULT that no single rule recognizes part by part: literals,
	 * operators, the current user, common functions and job function mappings.
	 */
	private static Result compound(final String sql, final Column source, final DefaultExpressionSupport sourceSupport,
			final Column target, final DefaultExpressionSupport targetSupport, final Dialect targetDialect,
			final Options options) {
		final String name = source.getName();
		// The current date/time inside the expression converts as if it were the
		// whole DEFAULT of the column.
		final java.util.function.Function<String, Result> temporal = term -> {
			if (!(sourceSupport.parse(term, source) instanceof DefaultExpression.CurrentTime current)) {
				return null;
			}
			if (targetSupport.storedKind(target) != null) {
				return temporal(term, current.semantics(), source, sourceSupport, target, targetSupport, targetDialect,
						options);
			}
			// Inside a function of a column that is not a date/time (DATEDIFF): convert as
			// a value of the term's own kind.
			final var type = current.semantics().kind() == TemporalSemantics.TemporalKind.DATE
					? com.sqlapp.data.db.datatype.DataType.DATE
					: com.sqlapp.data.db.datatype.DataType.TIMESTAMP;
			return temporal(term, current.semantics(), new Column(source.getName()).setDataType(type), sourceSupport,
					new Column(target.getName()).setDataType(type), targetSupport, targetDialect, options);
		};
		final var rewrite = DefaultExpressionRewriter.rewrite(sql, sourceSupport, targetSupport, target,
				options.mappings(), temporal, CheckConditionMigration.typeWriter(targetDialect));
		if (rewrite.sql() == null) {
			return requiresAction(sql, "unrecognized", "DEFAULT_UNRECOGNIZED",
					"Column " + name + ": DEFAULT " + sql + " is not recognized for " + targetDialect.getProductName()
							+ (rewrite.unsupported() == null ? ""
									: " (no translation for " + rewrite.unsupported() + ")")
							+ "; it is omitted until replaced or explicitly removed.");
		}
		final List<Difference> differences = new ArrayList<>();
		final List<MigrationDiagnostic> diagnostics = new ArrayList<>();
		for (final Result term : rewrite.terms()) {
			differences.addAll(term.differences());
			diagnostics.addAll(term.diagnostics());
		}
		for (final String note : rewrite.notes()) {
			add(differences, diagnostics, Difference.FUNCTION_SEMANTICS, options, "Column " + name + ": " + note + ".");
		}
		final boolean mapped = !rewrite.mappings().isEmpty();
		if (mapped) {
			diagnostics.add(new MigrationDiagnostic(Severity.INFO, "DEFAULT_MAPPED",
					"Column " + name + ": DEFAULT " + sql + " rewritten to " + rewrite.sql() + " by "
							+ String.join(", ", rewrite.mappings())
							+ "; arguments are converted, the mapped functions are not verified."));
		}
		final Outcome outcome = mapped ? Outcome.MAPPED
				: differences.stream().anyMatch(Difference::isTranslation) ? Outcome.CONVERTED_APPROXIMATE
						: Outcome.CONVERTED_EXACT;
		return new Result(outcome, sql, rewrite.sql(), "expression", differences.stream().distinct().toList(),
				mapped ? Verification.UNCHECKED : Verification.STATICALLY_CHECKED, diagnostics);
	}

	private static Result mapped(final String sql, final String name, final List<Mapping> mappings) {
		if (mappings.isEmpty()) {
			return null;
		}
		final List<DefaultExpressionTokens.Token> tokens = DefaultExpressionTokens.tokenize(sql);
		if (tokens == null) {
			return null;
		}
		for (final Mapping mapping : mappings) {
			final String target = mapping.apply(sql, tokens);
			if (target != null) {
				return new Result(Outcome.MAPPED, sql, target, "job-mapping", List.of(), Verification.UNCHECKED,
						List.of(new MigrationDiagnostic(Severity.INFO, "DEFAULT_MAPPED", "Column " + name + ": DEFAULT "
								+ sql + " rewritten to " + target + " by " + mapping.describe()
								+ (mapping instanceof Mapping.Function ? "; arguments are copied unchanged." : ".")
								+ " The target SQL is not verified.")));
			}
		}
		return null;
	}

	private static Result string(final String sql, final DefaultExpression.StringLiteral string, final Column source,
			final Column target, final DefaultExpressionSupport support) {
		final String literal = support.stringLiteral(string.value(), target);
		if (isCharacter(target) || target.getDataType() == null) {
			return exact(sql, literal, "literal-string");
		}
		return new Result(Outcome.CONVERTED_EXACT, sql, literal, "literal-string", List.of(),
				Verification.STATICALLY_CHECKED,
				List.of(new MigrationDiagnostic(Severity.INFO, "DEFAULT_LITERAL_TARGET_PARSED",
						"Column " + source.getName() + ": string DEFAULT " + sql + " is interpreted by the target type "
								+ target.getDataType() + "; check its format on the target.")));
	}

	private static Result bits(final String sql, final String bits, final Column source, final Column target,
			final DefaultExpressionSupport support) {
		if (target.getDataType() == DataType.BIT || target.getDataType() == DataType.VARBIT) {
			return exact(sql, support.bitLiteral(bits, target), "literal-bit");
		}
		if (target.getDataType() == DataType.BOOLEAN && bits.length() == 1) {
			return exact(sql, support.booleanLiteral("1".equals(bits), target), "literal-boolean");
		}
		return requiresAction(sql, "literal-bit", "DEFAULT_TARGET_TYPE", "Column " + source.getName()
				+ ": bit string DEFAULT " + sql + " has no translation for target type " + target.getDataType() + ".");
	}

	private static Result bool(final String sql, final boolean value, final Column source, final Column target,
			final DefaultExpressionSupport support) {
		if (target.getDataType() == DataType.BOOLEAN) {
			return exact(sql, support.booleanLiteral(value, target), "literal-boolean");
		}
		if (target.getDataType() == DataType.BIT && (target.getLength() == null || target.getLength() == 1L)) {
			return exact(sql, support.bitLiteral(value ? "1" : "0", target), "literal-bit");
		}
		return requiresAction(sql, "literal-boolean", "DEFAULT_TARGET_TYPE", "Column " + source.getName()
				+ ": boolean DEFAULT " + sql + " has no translation for target type " + target.getDataType() + ".");
	}

	private static Result numeric(final String sql, final DefaultExpression.NumericLiteral number, final Column source,
			final Column target, final DefaultExpressionSupport support) {
		if (target.getDataType() == DataType.BOOLEAN) {
			if (source.getDataType() == DataType.BOOLEAN && ("0".equals(number.text()) || "1".equals(number.text()))) {
				return exact(sql, support.booleanLiteral("1".equals(number.text()), target), "literal-boolean");
			}
			return requiresAction(sql, "literal-boolean", "DEFAULT_UNRECOGNIZED", "Column " + source.getName()
					+ ": numeric DEFAULT " + sql + " cannot be interpreted as a boolean value.");
		}
		return exact(sql, number.text(), "literal-number");
	}

	private static Result temporal(final String sql, final TemporalSemantics function, final Column source,
			final DefaultExpressionSupport sourceSupport, final Column target, final DefaultExpressionSupport support,
			final Dialect targetDialect, final Options options) {
		final String name = source.getName();
		final TemporalKind targetKind = support.storedKind(target);
		if (targetKind == null) {
			return requiresAction(sql, "temporal", "DEFAULT_TARGET_TYPE",
					"Column " + name + ": current date/time DEFAULT " + sql + " has no translation for target type "
							+ target.getDataType() + ".");
		}
		final TemporalSemantics stored = storedSemantics(function, source, sourceSupport.storedKind(source));
		if (stored.kind() == TemporalKind.DATE && targetKind.hasTime()) {
			return requiresAction(sql, "temporal", "DEFAULT_DATE_IN_DATETIME",
					"Column " + name + ": DEFAULT " + sql + " stores the current date at midnight; "
							+ targetDialect.getProductName()
							+ " has no equivalent date/time candidate. Replace the DEFAULT explicitly.");
		}
		final Integer targetPrecision = precisionOf(target, targetKind);
		final var selection = TemporalTranslator.select(stored, targetKind, targetPrecision,
				support.temporalCandidates(target));
		if (selection.isEmpty()) {
			return requiresAction(sql, "temporal", "DEFAULT_NO_CANDIDATE", "Column " + name + ": "
					+ targetDialect.getProductName() + " has no current date/time DEFAULT for " + targetKind + ".");
		}
		final TemporalCandidate selected = selection.get().candidate();
		final TemporalSemantics chosen = selected.semantics();
		final List<Difference> differences = new ArrayList<>();
		final List<MigrationDiagnostic> diagnostics = new ArrayList<>();
		for (final Difference difference : selection.get().differences()) {
			add(differences, diagnostics, difference, options, switch (difference) {
			case UNKNOWN_SEMANTICS ->
				"Column " + name + ": semantics of " + sql + " or " + selected.sql() + " are not fully known.";
			case TIME_BASIS -> "Column " + name + ": " + sql + " uses " + describe(stored.basis()) + " but "
					+ selected.sql() + " uses " + describe(chosen.basis()) + ".";
			case EVALUATION_POINT -> "Column " + name + ": " + sql + " is evaluated at " + describe(stored.point())
					+ " but " + selected.sql() + " at " + describe(chosen.point()) + ".";
			case PRECISION -> "Column " + name + ": fractional seconds " + stored.precision() + " of " + sql
					+ " become " + TemporalTranslator.min(chosen.precision(), targetPrecision) + " in the target.";
			default -> "Column " + name + ": " + difference + ".";
			});
		}
		coercion(stored.kind(), targetKind, name, differences, diagnostics, options);
		final boolean approximate = differences.stream().anyMatch(Difference::isTranslation);
		final Outcome outcome = approximate ? Outcome.CONVERTED_APPROXIMATE : Outcome.CONVERTED_EXACT;
		return new Result(outcome, sql, selected.sql(), "temporal", differences, Verification.STATICALLY_CHECKED,
				diagnostics);
	}

	private static Result sequence(final String sql, final DefaultExpression.SequenceNextValue sequence,
			final String name, final DefaultExpressionSupport support, final Dialect targetDialect,
			final Options options) {
		final String schema = options.sequenceSchema() != null ? options.sequenceSchema() : sequence.schema();
		final String target = support.sequenceNextValue(schema, sequence.name());
		if (target == null) {
			return requiresAction(sql, "sequence", "DEFAULT_SEQUENCE_UNSUPPORTED",
					"Column " + name + ": " + targetDialect.getProductName() + " cannot use sequence " + sequence.name()
							+ " in a column DEFAULT. Use an identity column or set a column decision.");
		}
		return new Result(Outcome.CONVERTED_EXACT, sql, target, "sequence", List.of(), Verification.UNCHECKED,
				List.of(new MigrationDiagnostic(Severity.INFO, "DEFAULT_SEQUENCE",
						"Column " + name + ": DEFAULT " + target + " requires sequence "
								+ (schema == null ? "" : schema + ".") + sequence.name() + " in the target.")));
	}

	private static Result uuid(final String sql, final UuidSemantics function, final Column source,
			final DefaultExpressionSupport sourceSupport, final Column target, final DefaultExpressionSupport support,
			final Dialect targetDialect, final Options options) {
		final String name = source.getName();
		final UuidSemantics stored = storedUuid(function, sourceSupport.storedUuidForm(source), sourceSupport);
		UuidSemantics.Form targetForm = support.storedUuidForm(target);
		if (targetForm == null) {
			return requiresAction(sql, "uuid", "DEFAULT_TARGET_TYPE", "Column " + name + ": generated UUID DEFAULT "
					+ sql + " has no translation for target type " + target.getDataType() + ".");
		}
		if (targetForm == UuidSemantics.Form.TEXT && stored.form() == UuidSemantics.Form.HEX) {
			targetForm = UuidSemantics.Form.HEX;
		}
		final UuidSemantics.Form form = targetForm;
		final List<UuidCandidate> candidates = support.uuidCandidates(form).stream()
				.filter(candidate -> candidate.semantics().form() == form).toList();
		if (candidates.isEmpty()) {
			return requiresAction(sql, "uuid", "DEFAULT_NO_CANDIDATE", "Column " + name + ": "
					+ targetDialect.getProductName() + " has no generated UUID DEFAULT for " + describe(form) + ".");
		}
		UuidCandidate selected = candidates.getFirst();
		int best = Integer.MAX_VALUE;
		for (final UuidCandidate candidate : candidates) {
			final UuidSemantics semantics = candidate.semantics();
			final int score = (sameVersion(semantics, stored) ? 0 : 2)
					+ (form.hasCase() && stored.form().hasCase() && semantics.uppercase() != stored.uppercase() ? 1
							: 0);
			if (score < best) {
				best = score;
				selected = candidate;
			}
		}
		final UuidSemantics chosen = selected.semantics();
		final List<Difference> differences = new ArrayList<>();
		final List<MigrationDiagnostic> diagnostics = new ArrayList<>();
		if (!sameVersion(chosen, stored)) {
			add(differences, diagnostics, Difference.UUID_VERSION, options,
					"Column " + name + ": " + sql + " generates " + describe(stored.version()) + " UUIDs but "
							+ selected.sql() + " generates " + describe(chosen.version()) + " UUIDs.");
		}
		if (stored.form().hasCase() && form.hasCase()) {
			if (stored.form() != form) {
				add(differences, diagnostics, Difference.UUID_TEXT_FORMAT, options, "Column " + name + ": " + sql
						+ " stores " + describe(stored.form()) + " but " + selected.sql() + " " + describe(form) + ".");
			}
			if (stored.uppercase() != chosen.uppercase()) {
				add(differences, diagnostics, Difference.UUID_TEXT_CASE, options,
						"Column " + name + ": " + sql + " stores " + (stored.uppercase() ? "upper" : "lower")
								+ "-case digits but " + selected.sql() + " " + (chosen.uppercase() ? "upper" : "lower")
								+ "-case digits.");
			}
		}
		final Outcome outcome = differences.isEmpty() ? Outcome.CONVERTED_EXACT : Outcome.CONVERTED_APPROXIMATE;
		return new Result(outcome, sql, selected.sql(), "uuid", differences, Verification.STATICALLY_CHECKED,
				diagnostics);
	}

	/**
	 * Whether two generation methods match. Product-specific layouts of different
	 * products never match.
	 */
	private static boolean sameVersion(final UuidSemantics left, final UuidSemantics right) {
		return left.version() == right.version() && left.version() != UuidSemantics.Version.PRODUCT_SPECIFIC;
	}

	/**
	 * Semantics of the generated UUID the source column stores: a native value
	 * stored in a character column becomes text in the source dialect's letter
	 * case, text in a native column becomes native; other values keep the
	 * representation the expression produces.
	 */
	private static UuidSemantics storedUuid(final UuidSemantics function, final UuidSemantics.Form columnForm,
			final DefaultExpressionSupport sourceSupport) {
		if (columnForm == null || columnForm == function.form()) {
			return function;
		}
		if (function.form() == UuidSemantics.Form.NATIVE && columnForm.hasCase()) {
			return function.withForm(UuidSemantics.Form.TEXT, sourceSupport.uuidTextUppercase());
		}
		if (function.form() == UuidSemantics.Form.TEXT && columnForm == UuidSemantics.Form.NATIVE) {
			return function.withForm(UuidSemantics.Form.NATIVE, false);
		}
		return function;
	}

	private static String describe(final UuidSemantics.Version version) {
		return switch (version) {
		case RANDOM -> "random (version 4)";
		case TIME_BASED -> "time-based (version 1)";
		case TIME_ORDERED -> "time-ordered";
		case PRODUCT_SPECIFIC -> "product-specific";
		};
	}

	private static String describe(final UuidSemantics.Form form) {
		return switch (form) {
		case NATIVE -> "a native UUID";
		case TEXT -> "36-character text";
		case HEX -> "32 hexadecimal digits";
		case BINARY -> "16 bytes";
		};
	}

	/**
	 * Semantics of the value the source column stores, after coercion to the source
	 * column type. A session-local value stored in a column with a time zone is
	 * interpreted in the session zone, which yields the current instant; an instant
	 * stored without its offset becomes session-local time. Dialects whose
	 * functions carry another offset recognize them per column. A date-only value
	 * keeps its kind in a date/time column, because it is stored as midnight.
	 */
	private static TemporalSemantics storedSemantics(final TemporalSemantics function, final Column source,
			final TemporalKind sourceKind) {
		TemporalSemantics stored = function;
		if (sourceKind != null && sourceKind != function.kind() && function.kind() != TemporalKind.DATE) {
			if (sourceKind.hasTimeZone() && !function.kind().hasTimeZone()
					&& function.basis() == TimeBasis.SESSION_TIME_ZONE) {
				stored = new TemporalSemantics(function.point(), TimeBasis.INSTANT, sourceKind, function.precision());
			} else if (!sourceKind.hasTimeZone() && function.kind().hasTimeZone()
					&& function.basis() == TimeBasis.INSTANT) {
				stored = new TemporalSemantics(function.point(), TimeBasis.SESSION_TIME_ZONE, sourceKind,
						function.precision());
			} else {
				stored = stored.withKind(sourceKind);
			}
		}
		final Integer columnPrecision = precisionOf(source, stored.kind());
		if (stored.kind().hasTime()) {
			stored = stored.withPrecision(TemporalTranslator.min(stored.precision(), columnPrecision));
		}
		return stored;
	}

	private static void coercion(final TemporalKind source, final TemporalKind target, final String name,
			final List<Difference> differences, final List<MigrationDiagnostic> diagnostics, final Options options) {
		if (source == target) {
			return;
		}
		if (source.hasTime() && !target.hasTime()) {
			add(differences, diagnostics, Difference.COLUMN_TIME_REMOVED, options, "Column " + name
					+ ": the target column type stores no time of day; the DEFAULT keeps only the date.");
		}
		if (source.hasDate() && !target.hasDate()) {
			add(differences, diagnostics, Difference.COLUMN_DATE_REMOVED, options,
					"Column " + name + ": the target column type stores no date; the DEFAULT keeps only the time.");
		}
		if (source.hasTimeZone() && !target.hasTimeZone()) {
			add(differences, diagnostics, Difference.COLUMN_TIME_ZONE_REMOVED, options,
					"Column " + name + ": the target column type stores no time zone offset.");
		} else if (!source.hasTimeZone() && target.hasTimeZone()) {
			add(differences, diagnostics, Difference.COLUMN_TIME_ZONE_ADDED, options,
					"Column " + name + ": the target column type stores a time zone the source value did not have.");
		}
	}

	private static void add(final List<Difference> differences, final List<MigrationDiagnostic> diagnostics,
			final Difference difference, final Options options, final String message) {
		differences.add(difference);
		final Severity severity = options.severity(difference);
		diagnostics.add(new MigrationDiagnostic(severity, "DEFAULT_" + difference.name(), message));
	}

	private static Integer precisionOf(final Column column, final TemporalKind kind) {
		if (kind == null || !kind.hasTime()) {
			return null;
		}
		final Long length = column.getLength();
		if (length == null || length < 0 || length > 12) {
			return null;
		}
		return length.intValue();
	}

	private static String describe(final TimeBasis basis) {
		return switch (basis) {
		case SESSION_TIME_ZONE -> "the session time zone";
		case SERVER_CLOCK -> "the database server clock";
		case UTC -> "UTC";
		case INSTANT -> "an absolute instant";
		case UNKNOWN -> "an unknown time basis";
		};
	}

	private static String describe(final EvaluationPoint point) {
		return switch (point) {
		case TRANSACTION_START -> "transaction start";
		case STATEMENT_START -> "statement start";
		case CALL -> "each call";
		case UNKNOWN -> "an unknown point";
		};
	}

	private static Result exact(final String sql, final String target, final String rule) {
		return new Result(Outcome.CONVERTED_EXACT, sql, target, rule, List.of(), Verification.STATICALLY_CHECKED,
				List.of());
	}

	private static Result requiresAction(final String sql, final String rule, final String code, final String message) {
		return new Result(Outcome.REQUIRES_ACTION, sql, null, rule, List.of(), Verification.UNCHECKED,
				List.of(new MigrationDiagnostic(Severity.UNRESOLVED, code, message)));
	}

	/** Whether the column type is a character string type. */
	static boolean isCharacter(final Column column) {
		final DataType type = column.getDataType();
		return type != null && type != DataType.BIT && type.getMetaTtype() == MetaType.CHARACTER;
	}
}
