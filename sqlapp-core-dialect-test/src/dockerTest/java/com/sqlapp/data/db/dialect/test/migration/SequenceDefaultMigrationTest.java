package com.sqlapp.data.db.dialect.test.migration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.data.db.dialect.defaultvalue.DefaultExpression;
import com.sqlapp.data.db.dialect.defaultvalue.DefaultValueMigration;
import com.sqlapp.data.db.dialect.defaultvalue.DefaultValueMigration.Outcome;
import com.sqlapp.data.schemas.Column;

/** Sequence references in defaults between products, without a database. */
class SequenceDefaultMigrationTest {
	private static final Dialect SQL_SERVER = dialect("Microsoft SQL Server", 16, 0);
	private static final Dialect SQL_SERVER_2008 = dialect("Microsoft SQL Server", 10, 0);
	private static final Dialect POSTGRES = dialect("PostgreSQL", 17, 0);
	private static final Dialect MYSQL = dialect("MySQL", 8, 4);
	private static final Dialect MARIADB = dialect("MariaDB", 11, 8);
	private static final Dialect MARIADB_102 = dialect("MariaDB", 10, 2);
	private static final Dialect ORACLE = dialect("Oracle", 23, 0);
	private static final Dialect ORACLE_11 = dialect("Oracle", 11, 2);
	private static final Dialect SQLITE = dialect("SQLite", 3, 45);

	private static Dialect dialect(final String name, final int major, final int minor) {
		return DialectResolver.getInstance().getDialect(name, major, minor, 0);
	}

	private static Column column(final String defaultValue) {
		return new Column("id").setDataType(DataType.BIGINT).setDefaultValue(defaultValue);
	}

	private static DefaultValueMigration.Result convert(final Dialect source, final String sql, final Dialect target,
			final String schema) {
		return DefaultValueMigration.convert(column(sql), source, column(null), target,
				DefaultValueMigration.Options.DEFAULT.withSequenceSchema(schema), null);
	}

	private static DefaultExpression parse(final Dialect dialect, final String sql) {
		return dialect.getDefaultExpressionSupport().parse(sql, column(null));
	}

	@Test
	void recognizesEachProductsForm() {
		assertEquals(new DefaultExpression.SequenceNextValue("dbo", "order_seq"),
				parse(SQL_SERVER, "(NEXT VALUE FOR [dbo].[order_seq])"));
		assertEquals(new DefaultExpression.SequenceNextValue(null, "s"), parse(SQL_SERVER, "next value for s"));
		assertEquals(new DefaultExpression.SequenceNextValue("app", "Order Seq"),
				parse(POSTGRES, "nextval('app.\"Order Seq\"'::regclass)"));
		assertEquals(new DefaultExpression.SequenceNextValue(null, "s1"), parse(POSTGRES, "nextval('s1')"));
		assertEquals(new DefaultExpression.SequenceNextValue("SCOTT", "S1"),
				parse(ORACLE, "\"SCOTT\".\"S1\".\"NEXTVAL\""));
		assertEquals(new DefaultExpression.SequenceNextValue(null, "S1"), parse(ORACLE, "s1.nextval"));
		assertEquals(new DefaultExpression.SequenceNextValue("test", "s1"), parse(MARIADB, "nextval(`test`.`s1`)"));
		assertEquals(new DefaultExpression.SequenceNextValue(null, "s1"), parse(MARIADB, "NEXT VALUE FOR s1"));
		assertEquals(DefaultExpression.Unrecognized.class, parse(POSTGRES, "nextval('s1', 2)").getClass());
		assertEquals(DefaultExpression.Unrecognized.class, parse(ORACLE, "S1.CURRVAL").getClass());
	}

	@Test
	void rendersForTheTargetSchemaOrKeepsTheSourceSchema() {
		final var postgres = convert(SQL_SERVER, "NEXT VALUE FOR dbo.order_seq", POSTGRES, "public");
		assertEquals("nextval('public.order_seq'::regclass)", postgres.targetExpression());
		assertEquals(Outcome.CONVERTED_EXACT, postgres.outcome());
		assertEquals("DEFAULT_SEQUENCE", postgres.diagnostics().getFirst().code());
		assertEquals("nextval('dbo.order_seq'::regclass)",
				convert(SQL_SERVER, "NEXT VALUE FOR dbo.order_seq", POSTGRES, null).targetExpression());
		assertEquals("nextval('dbo.\"Order Seq\"'::regclass)",
				convert(SQL_SERVER, "NEXT VALUE FOR [dbo].[Order Seq]", POSTGRES, null).targetExpression());
		assertEquals("nextval('public.\"S1\"'::regclass)",
				convert(ORACLE, "\"SCOTT\".\"S1\".\"NEXTVAL\"", POSTGRES, "public").targetExpression());
		assertEquals("NEXT VALUE FOR app.s1",
				convert(POSTGRES, "nextval('app.s1'::regclass)", SQL_SERVER, null).targetExpression());
		assertEquals("APP.\"s1\".NEXTVAL",
				convert(POSTGRES, "nextval('s1'::regclass)", ORACLE, "APP").targetExpression());
		assertEquals("(NEXT VALUE FOR test.s1)",
				convert(POSTGRES, "nextval('s1'::regclass)", MARIADB, "test").targetExpression());
		assertEquals("nextval('test.s1'::regclass)",
				convert(MARIADB, "nextval(`test`.`s1`)", POSTGRES, null).targetExpression());
	}

	@Test
	void sameProductKeepsTheTextUnlessTheSchemaChanges() {
		final var same = convert(SQL_SERVER, "NEXT VALUE FOR dbo.s1", SQL_SERVER, "dbo");
		assertEquals(Outcome.PRESERVED, same.outcome());
		final var moved = convert(SQL_SERVER, "NEXT VALUE FOR dbo.s1", SQL_SERVER, "app");
		assertEquals("NEXT VALUE FOR app.s1", moved.targetExpression());
		assertEquals(Outcome.CONVERTED_EXACT, moved.outcome());
	}

	@Test
	void reportsTargetsWithoutSequenceDefaults() {
		for (final Dialect target : new Dialect[] { MYSQL, SQLITE, SQL_SERVER_2008, ORACLE_11, MARIADB_102 }) {
			final var result = convert(POSTGRES, "nextval('dbo.s1'::regclass)", target, null);
			assertEquals(Outcome.REQUIRES_ACTION, result.outcome(), target.toString());
			assertNull(result.targetExpression());
			assertEquals("DEFAULT_SEQUENCE_UNSUPPORTED", result.diagnostics().getFirst().code());
		}
		final Column serial = column("nextval('t_id_seq'::regclass)").setIdentity(true);
		final var generator = DefaultValueMigration.convert(serial, POSTGRES, column(null).setIdentity(true),
				SQL_SERVER, DefaultValueMigration.Options.DEFAULT, null);
		assertEquals(Outcome.GENERATOR, generator.outcome());
	}
}
