package com.sqlapp.data.db.dialect.mariadb;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.defaultvalue.DefaultExpression;
import com.sqlapp.data.db.dialect.defaultvalue.DefaultExpressionTokens;
import com.sqlapp.data.db.dialect.mysql.MySqlDefaultExpressionSupport;
import com.sqlapp.data.db.dialect.defaultvalue.UuidCandidate;
import com.sqlapp.data.db.dialect.defaultvalue.UuidSemantics;
import com.sqlapp.data.db.dialect.defaultvalue.UuidSemantics.Form;
import com.sqlapp.data.db.dialect.defaultvalue.UuidSemantics.Version;
import java.util.List;

/**
 * MariaDB default expressions: the MySQL forms, with expression defaults from
 * MariaDB 10.2.
 */
public class MariadbDefaultExpressionSupport extends MySqlDefaultExpressionSupport {

	public MariadbDefaultExpressionSupport(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected boolean supportsExpressionDefaults() {
		return getDialect() instanceof Mariadb10_20;
	}

	/** {@code UUID_V4()} and {@code UUID_V7()} were added in MariaDB 11.7. */
	@Override
	protected java.util.Map<String, UuidSemantics> uuidFunctions() {
		return java.util.Map.of("uuid", new UuidSemantics(Version.TIME_BASED, Form.TEXT, false), "uuid_v4",
				new UuidSemantics(Version.RANDOM, Form.TEXT, false), "uuid_v7",
				new UuidSemantics(Version.TIME_ORDERED, Form.TEXT, false));
	}

	@Override
	public List<UuidCandidate> uuidCandidates(final Form form) {
		if (!(getDialect() instanceof Mariadb11_80)) {
			return super.uuidCandidates(form);
		}
		final List<UuidCandidate> candidates = new java.util.ArrayList<>();
		for (final String function : List.of("uuid_v4()", "uuid_v7()")) {
			final Version version = function.startsWith("uuid_v4") ? Version.RANDOM : Version.TIME_ORDERED;
			switch (form) {
			case TEXT -> {
				candidates.add(new UuidCandidate("(" + function + ")", new UuidSemantics(version, form, false)));
				candidates.add(new UuidCandidate("(upper(" + function + "))", new UuidSemantics(version, form, true)));
			}
			case HEX -> {
				candidates.add(new UuidCandidate("(replace(" + function + ",'-',''))",
						new UuidSemantics(version, form, false)));
				candidates.add(new UuidCandidate("(upper(replace(" + function + ",'-','')))",
						new UuidSemantics(version, form, true)));
			}
			case BINARY -> candidates.add(
					new UuidCandidate("(unhex(replace(" + function + ",'-','')))", UuidSemantics.of(version, form)));
			default -> {
			}
			}
		}
		candidates.addAll(super.uuidCandidates(form));
		return candidates;
	}

	/** MariaDB has no {@code UUID_TO_BIN}. */
	@Override
	protected List<UuidCandidate> binaryUuidCandidates() {
		return List.of(new UuidCandidate("(unhex(replace(uuid(),'-','')))",
				UuidSemantics.of(Version.TIME_BASED, Form.BINARY)));
	}

	/** {@code NEXT VALUE FOR s}, {@code nextval(s)} or {@code NEXTVAL(s)}. */
	@Override
	protected DefaultExpression.SequenceNextValue parseSequence(final List<DefaultExpressionTokens.Token> tokens) {
		final var next = nextValueFor(tokens);
		if (next != null) {
			return next;
		}
		if (tokens.size() < 4 || !tokens.get(0).isName("nextval") || !tokens.get(1).isSymbol("(")
				|| !tokens.getLast().isSymbol(")")) {
			return null;
		}
		return sequenceName(tokens.subList(2, tokens.size() - 1));
	}

	/** Sequences exist from MariaDB 10.3; the schema is the database. */
	@Override
	public String sequenceNextValue(final String schema, final String name) {
		return getDialect() instanceof Mariadb10_30 ? "(NEXT VALUE FOR " + qualifiedName(schema, name) + ")" : null;
	}
}
