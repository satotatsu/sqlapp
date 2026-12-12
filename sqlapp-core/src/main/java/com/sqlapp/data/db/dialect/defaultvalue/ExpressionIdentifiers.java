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
import java.util.Map;
import java.util.function.UnaryOperator;

import com.sqlapp.data.db.dialect.defaultvalue.DefaultExpressionTokens.Token;
import com.sqlapp.data.db.dialect.defaultvalue.DefaultExpressionTokens.Type;

/**
 * Renames column references in SQL text (CHECK conditions, computed columns,
 * index predicates) token by token and keeps everything else as written.
 */
public final class ExpressionIdentifiers {

	private ExpressionIdentifiers() {
	}

	/**
	 * Renames the identifiers that name a renamed column. A name followed by
	 * {@code (} (a function) or {@code .} (a qualifier) is kept; the last part of a
	 * qualified name is renamed. Text inside literals and comments is kept.
	 *
	 * @param sql     SQL text, or {@code null}
	 * @param renames new names by old name, compared without case
	 * @param quote   writes a new name for the product of the text
	 * @return the renamed text, the text itself when nothing is renamed, or
	 *         {@code null} when the text cannot be read
	 */
	public static String rename(final String sql, final Map<String, String> renames,
			final UnaryOperator<String> quote) {
		if (sql == null || renames.isEmpty()) {
			return sql;
		}
		final List<Token> tokens = DefaultExpressionTokens.tokenize(sql);
		if (tokens == null) {
			return null;
		}
		final Map<String, String> byName = new java.util.HashMap<>();
		renames.forEach((from, to) -> {
			if (!from.equals(to)) {
				byName.put(from.toLowerCase(Locale.ROOT), to);
			}
		});
		if (byName.isEmpty()) {
			return sql;
		}
		final StringBuilder builder = new StringBuilder(sql.length() + 16);
		int copied = 0;
		for (int i = 0; i < tokens.size(); i++) {
			final Token token = tokens.get(i);
			if (token.type() != Type.IDENTIFIER && token.type() != Type.QUOTED_IDENTIFIER) {
				continue;
			}
			final Token next = i + 1 < tokens.size() ? tokens.get(i + 1) : null;
			if (next != null && (next.isSymbol("(") || next.isSymbol("."))) {
				continue;
			}
			final String renamed = byName.get(token.lower());
			if (renamed == null) {
				continue;
			}
			builder.append(sql, copied, token.start()).append(quote.apply(renamed));
			copied = token.end();
		}
		if (copied == 0) {
			return sql;
		}
		return builder.append(sql, copied, sql.length()).toString();
	}
}
