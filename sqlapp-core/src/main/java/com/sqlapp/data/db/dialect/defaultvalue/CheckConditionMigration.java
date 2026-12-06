/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core.
 *
 * sqlapp-core is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core.  If not, see <http://www.gnu.org/licenses/>.
 */
package com.sqlapp.data.db.dialect.defaultvalue;

import java.util.List;
import java.util.Locale;
import java.util.Objects;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.schemas.Column;

/**
 * Converts the condition of a CHECK constraint to another product, part by
 * part like a compound DEFAULT: column references, comparisons, AND, OR, NOT,
 * IN, BETWEEN, LIKE, IS NULL, and the literals, operators and functions of
 * compound DEFAULTs. PostgreSQL's stored forms ({@code = ANY (ARRAY[...])},
 * {@code ~~}, {@code ::text}) are read.
 */
public final class CheckConditionMigration {

	private CheckConditionMigration() {
	}

	/**
	 * Outcome.
	 *
	 * @param sourceExpression the condition as read from the source
	 * @param targetExpression the condition for the target, or {@code null} when
	 *                         a part has no translation
	 * @param differences      behavior that differs between the products
	 * @param mappings         job function mappings that were applied
	 * @param unsupported      the part without a translation, or {@code null}
	 */
	public record Result(String sourceExpression, String targetExpression, List<String> differences,
			List<String> mappings, String unsupported) {
		public Result {
			differences = differences == null ? List.of() : List.copyOf(differences);
			mappings = mappings == null ? List.of() : List.copyOf(mappings);
		}

		/** Whether the condition can be created on the target. */
		public boolean converted() {
			return targetExpression != null;
		}
	}

	/**
	 * Converts a condition.
	 *
	 * @param expression    source condition
	 * @param columns       target columns the condition refers to by name
	 * @param sourceDialect source product, or {@code null} when unknown
	 * @param targetDialect target product
	 * @param mappings      job mappings; function mappings rename calls
	 * @return the condition unchanged for the same product
	 */
	public static Result convert(final String expression, final List<Column> columns, final Dialect sourceDialect,
			final Dialect targetDialect, final List<DefaultValueMigration.Mapping> mappings) {
		return convert(expression, columns, sourceDialect, targetDialect, mappings, false);
	}

	/**
	 * Converts the predicate of a filtered (partial) index. On SQL Server, which
	 * allows only comparisons of columns with literals there, a predicate with a
	 * function or an operator has no translation.
	 *
	 * @see #convert(String, List, Dialect, Dialect, List)
	 */
	public static Result convertIndexPredicate(final String expression, final List<Column> columns,
			final Dialect sourceDialect, final Dialect targetDialect,
			final List<DefaultValueMigration.Mapping> mappings) {
		return convert(expression, columns, sourceDialect, targetDialect, mappings, true);
	}

	private static Result convert(final String expression, final List<Column> columns, final Dialect sourceDialect,
			final Dialect targetDialect, final List<DefaultValueMigration.Mapping> mappings,
			final boolean indexPredicate) {
		if (expression == null || expression.isBlank() || sourceDialect == null
				|| sameProduct(sourceDialect, targetDialect)) {
			return new Result(expression, expression, List.of(), List.of(), null);
		}
		final DefaultExpressionSupport source = sourceDialect.getDefaultExpressionSupport();
		final DefaultExpressionSupport target = targetDialect.getDefaultExpressionSupport();
		if (source == null || target == null) {
			return new Result(expression, null, List.of(), List.of(),
					"expressions of " + (source == null ? sourceDialect : targetDialect).getProductName());
		}
		final var rewrite = DefaultExpressionRewriter.rewriteCondition(expression, source, target, columns,
				targetDialect::quote, mappings);
		if (indexPredicate && rewrite.sql() != null && rewrite.computed()
				&& !target.indexPredicateAllowsExpressions()) {
			return new Result(expression, null, rewrite.notes(), rewrite.mappings(), "functions or operators ("
					+ targetDialect.getProductName() + " filtered indexes allow only comparisons with literals)");
		}
		return new Result(expression, rewrite.sql(), rewrite.notes(), rewrite.mappings(), rewrite.unsupported());
	}

	/**
	 * Converts the expression of a computed column, like a condition but
	 * yielding a value; {@code CAST} and {@code CONVERT} to text and number types
	 * are written with the target's types.
	 *
	 * @see #convert(String, List, Dialect, Dialect, List)
	 */
	public static Result convertValue(final String expression, final List<Column> columns,
			final Dialect sourceDialect, final Dialect targetDialect,
			final List<DefaultValueMigration.Mapping> mappings) {
		if (expression == null || expression.isBlank() || sourceDialect == null
				|| sameProduct(sourceDialect, targetDialect)) {
			return new Result(expression, expression, List.of(), List.of(), null);
		}
		final DefaultExpressionSupport source = sourceDialect.getDefaultExpressionSupport();
		final DefaultExpressionSupport target = targetDialect.getDefaultExpressionSupport();
		if (source == null || target == null) {
			return new Result(expression, null, List.of(), List.of(),
					"expressions of " + (source == null ? sourceDialect : targetDialect).getProductName());
		}
		final var rewrite = DefaultExpressionRewriter.rewriteValue(expression, source, target, columns,
				targetDialect::quote, mappings, typeWriter(targetDialect));
		return new Result(expression, rewrite.sql(), rewrite.notes(), rewrite.mappings(), rewrite.unsupported());
	}

	/** Writes a cast type with the target's own type names. */
	static java.util.function.Function<DefaultExpressionRewriter.TypeSpec, String> typeWriter(
			final com.sqlapp.data.db.dialect.Dialect targetDialect) {
		return spec -> {
			final var builder = targetDialect.createSqlBuilder();
			builder.typeDefinition(spec.type(), null, spec.length(), spec.scale());
			return builder.toString().trim();
		};
	}

	/**
	 * Whether two conditions written for one product say the same, ignoring
	 * parentheses, spacing, case, casts to text and the order of OR terms, with
	 * IN and BETWEEN expanded: PostgreSQL stores {@code IN} as
	 * {@code = ANY (ARRAY[...])}, SQL Server as equalities joined by OR in
	 * reverse order. Dropping parentheses can equate conditions that group AND
	 * and OR differently; the comparison only avoids replacing a constraint.
	 *
	 * @param planned  condition planned for the target
	 * @param existing condition read from the target
	 * @param columns  target columns
	 * @param dialect  target product
	 */
	public static boolean equivalent(final String planned, final String existing, final List<Column> columns,
			final Dialect dialect) {
		if (Objects.equals(planned, existing)) {
			return true;
		}
		if (planned == null || existing == null) {
			return false;
		}
		final DefaultExpressionSupport support = dialect.getDefaultExpressionSupport();
		if (support == null) {
			return false;
		}
		final var left = DefaultExpressionRewriter.rewriteCondition(planned, support, support, columns, dialect::quote,
				List.of(), true);
		final var right = DefaultExpressionRewriter.rewriteCondition(existing, support, support, columns,
				dialect::quote, List.of(), true);
		return left.sql() != null && right.sql() != null && normalized(left.sql()).equals(normalized(right.sql()));
	}

	private static String normalized(final String sql) {
		return sql.replaceAll("[()\\s]", "").toLowerCase(Locale.ROOT);
	}

	private static boolean sameProduct(final Dialect source, final Dialect target) {
		return source.getProductName() != null && source.getProductName().equals(target.getProductName());
	}
}
