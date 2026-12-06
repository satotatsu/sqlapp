package com.sqlapp.data.db.dialect.test.migration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.data.db.dialect.defaultvalue.DefaultExpression;
import com.sqlapp.data.db.dialect.defaultvalue.DefaultValueMigration;
import com.sqlapp.data.db.dialect.defaultvalue.DefaultValueMigration.Difference;
import com.sqlapp.data.db.dialect.defaultvalue.DefaultValueMigration.Outcome;
import com.sqlapp.data.db.dialect.defaultvalue.UuidSemantics;
import com.sqlapp.data.db.dialect.defaultvalue.UuidSemantics.Form;
import com.sqlapp.data.db.dialect.defaultvalue.UuidSemantics.Version;
import com.sqlapp.data.schemas.Column;

/** Generated UUID defaults between products, without a database. */
class UuidDefaultMigrationTest {
	private static final Dialect SQL_SERVER = dialect("Microsoft SQL Server", 16, 0);
	private static final Dialect SQL_SERVER_2000 = dialect("Microsoft SQL Server", 8, 0);
	private static final Dialect POSTGRES = dialect("PostgreSQL", 17, 0);
	private static final Dialect POSTGRES_18 = dialect("PostgreSQL", 18, 0);
	private static final Dialect POSTGRES_12 = dialect("PostgreSQL", 12, 0);
	private static final Dialect MYSQL = dialect("MySQL", 8, 4);
	private static final Dialect MYSQL_57 = dialect("MySQL", 5, 7);
	private static final Dialect MARIADB = dialect("MariaDB", 11, 8);
	private static final Dialect MARIADB_10 = dialect("MariaDB", 10, 6);
	private static final Dialect ORACLE = dialect("Oracle", 23, 0);
	private static final Dialect SQLITE = dialect("SQLite", 3, 45);

	private static Dialect dialect(final String name, final int major, final int minor) {
		return DialectResolver.getInstance().getDialect(name, major, minor, 0);
	}

	private static Column column(final DataType type, final Integer length, final String defaultValue) {
		final Column column = new Column("guid").setDataType(type).setDefaultValue(defaultValue);
		if (length != null) {
			column.setLength(length);
		}
		return column;
	}

	private static DefaultValueMigration.Result convert(final Dialect source, final Column sourceColumn,
			final Dialect target, final DataType type, final Integer length) {
		return DefaultValueMigration.convert(sourceColumn, source, column(type, length, null), target,
				DefaultValueMigration.Options.DEFAULT, null);
	}

	private static UuidSemantics parse(final Dialect dialect, final String sql, final DataType type) {
		final var parsed = dialect.getDefaultExpressionSupport().parse(sql, column(type, null, null));
		return parsed instanceof DefaultExpression.GeneratedUuid uuid ? uuid.semantics() : null;
	}

	private static void assertResult(final DefaultValueMigration.Result result, final String target,
			final Outcome outcome, final List<Difference> differences) {
		assertEquals(target, result.targetExpression(), result.diagnostics().toString());
		assertEquals(outcome, result.outcome());
		assertEquals(differences, result.differences());
	}

	@Test
	void recognizesReaderFormsAndRepresentationWrappers() {
		final var random = UuidSemantics.of(Version.RANDOM, Form.NATIVE);
		assertEquals(random, parse(SQL_SERVER, "newid()", DataType.UUID));
		assertEquals(random, parse(SQL_SERVER, "(NEWID())", DataType.UUID));
		assertEquals(UuidSemantics.of(Version.PRODUCT_SPECIFIC, Form.NATIVE),
				parse(SQL_SERVER, "newsequentialid()", DataType.UUID));
		assertEquals(new UuidSemantics(Version.RANDOM, Form.TEXT, true),
				parse(SQL_SERVER, "CONVERT([varchar](36),newid())", DataType.VARCHAR));
		assertEquals(new UuidSemantics(Version.RANDOM, Form.TEXT, false),
				parse(SQL_SERVER, "lower(CONVERT(varchar(36),newid()))", DataType.VARCHAR));
		assertEquals(new UuidSemantics(Version.RANDOM, Form.HEX, true),
				parse(SQL_SERVER, "replace(CONVERT(varchar(36),newid()),'-','')", DataType.VARCHAR));
		assertEquals(UuidSemantics.of(Version.RANDOM, Form.BINARY),
				parse(SQL_SERVER, "CONVERT(binary(16),newid())", DataType.BINARY));
		assertNull(parse(SQL_SERVER, "newid(1)", DataType.UUID));
		assertNull(parse(SQL_SERVER, "replace(CONVERT(varchar(36),newid()),'-','x')", DataType.VARCHAR));

		assertEquals(random, parse(POSTGRES, "gen_random_uuid()", DataType.UUID));
		assertEquals(random, parse(POSTGRES, "public.uuid_generate_v4()", DataType.UUID));
		assertEquals(UuidSemantics.of(Version.TIME_BASED, Form.NATIVE),
				parse(POSTGRES, "uuid_generate_v1mc()", DataType.UUID));
		assertEquals(new UuidSemantics(Version.RANDOM, Form.TEXT, false),
				parse(POSTGRES, "(gen_random_uuid())::text", DataType.VARCHAR));
		assertEquals(new UuidSemantics(Version.RANDOM, Form.TEXT, false),
				parse(POSTGRES, "(gen_random_uuid())::character varying", DataType.VARCHAR));
		assertEquals(new UuidSemantics(Version.RANDOM, Form.HEX, false),
				parse(POSTGRES, "replace((gen_random_uuid())::text, '-'::text, ''::text)", DataType.VARCHAR));
		assertEquals(new UuidSemantics(Version.TIME_ORDERED, Form.TEXT, true),
				parse(POSTGRES_18, "upper((uuidv7())::text)", DataType.VARCHAR));
		assertEquals(UuidSemantics.of(Version.RANDOM, Form.BINARY),
				parse(POSTGRES, "uuid_send(gen_random_uuid())", DataType.VARBINARY));

		assertEquals(new UuidSemantics(Version.TIME_BASED, Form.TEXT, false), parse(MYSQL, "uuid()", DataType.CHAR));
		assertEquals(UuidSemantics.of(Version.TIME_BASED, Form.BINARY),
				parse(MYSQL, "uuid_to_bin(uuid())", DataType.BINARY));
		assertEquals(UuidSemantics.of(Version.TIME_ORDERED, Form.BINARY),
				parse(MYSQL, "(uuid_to_bin(uuid(),1))", DataType.BINARY));
		assertEquals(UuidSemantics.of(Version.TIME_BASED, Form.BINARY),
				parse(MARIADB, "unhex(replace(uuid(),'-',''))", DataType.BINARY));
		assertEquals(new UuidSemantics(Version.RANDOM, Form.TEXT, false), parse(MARIADB, "uuid_v4()", DataType.CHAR));

		assertEquals(UuidSemantics.of(Version.PRODUCT_SPECIFIC, Form.BINARY),
				parse(ORACLE, "SYS_GUID()", DataType.UUID));
		assertEquals(new UuidSemantics(Version.PRODUCT_SPECIFIC, Form.HEX, true),
				parse(ORACLE, "RAWTOHEX(SYS_GUID())", DataType.VARCHAR));
		assertEquals(new UuidSemantics(Version.PRODUCT_SPECIFIC, Form.TEXT, false), parse(ORACLE,
				"lower(regexp_replace(rawtohex(sys_guid()), '(.{8})(.{4})(.{4})(.{4})(.{12})', '\\1-\\2-\\3-\\4-\\5'))",
				DataType.VARCHAR));

		assertEquals(UuidSemantics.of(Version.PRODUCT_SPECIFIC, Form.BINARY),
				parse(SQLITE, "randomblob(16)", DataType.BLOB));
		assertEquals(new UuidSemantics(Version.PRODUCT_SPECIFIC, Form.HEX, false),
				parse(SQLITE, "lower(hex(randomblob(16)))", DataType.VARCHAR));
		assertNull(parse(SQLITE, "randomblob(8)", DataType.BLOB));
		final var sqliteText = SQLITE.getDefaultExpressionSupport().uuidCandidates(Form.TEXT).getFirst().sql();
		assertEquals(new UuidSemantics(Version.RANDOM, Form.TEXT, false),
				parse(SQLITE, sqliteText.replace(" ", ""), DataType.VARCHAR));
		assertNull(parse(SQLITE, "newid()", DataType.UUID));
	}

	@Test
	void sqlServerToOtherProducts() {
		final Column uuid = column(DataType.UUID, null, "newid()");
		assertResult(convert(SQL_SERVER, uuid, POSTGRES, DataType.UUID, null), "gen_random_uuid()",
				Outcome.CONVERTED_EXACT, List.of());
		assertResult(convert(SQL_SERVER, uuid, POSTGRES, DataType.VARCHAR, 36), "(gen_random_uuid())::text",
				Outcome.CONVERTED_EXACT, List.of());
		assertResult(convert(SQL_SERVER, uuid, MYSQL, DataType.UUID, null), "(uuid_to_bin(uuid()))",
				Outcome.CONVERTED_APPROXIMATE, List.of(Difference.UUID_VERSION));
		assertResult(convert(SQL_SERVER, uuid, MARIADB, DataType.CHAR, 36), "(uuid_v4())", Outcome.CONVERTED_EXACT,
				List.of());
		assertResult(convert(SQL_SERVER, uuid, MARIADB_10, DataType.CHAR, 36), "(uuid())",
				Outcome.CONVERTED_APPROXIMATE, List.of(Difference.UUID_VERSION));
		assertResult(convert(SQL_SERVER, uuid, ORACLE, DataType.UUID, null), "SYS_GUID()",
				Outcome.CONVERTED_APPROXIMATE, List.of(Difference.UUID_VERSION));
		assertResult(convert(SQL_SERVER, uuid, SQLITE, DataType.VARCHAR, 36),
				SQLITE.getDefaultExpressionSupport().uuidCandidates(Form.TEXT).getFirst().sql(),
				Outcome.CONVERTED_EXACT, List.of());
		assertResult(convert(SQL_SERVER, uuid, SQLITE, DataType.UUID, null), "(randomblob(16))",
				Outcome.CONVERTED_APPROXIMATE, List.of(Difference.UUID_VERSION));
		// Implicit conversion of newid() to varchar yields upper-case text.
		final Column text = column(DataType.VARCHAR, 36, "newid()");
		final var postgres = convert(SQL_SERVER, text, POSTGRES, DataType.VARCHAR, 36);
		assertResult(postgres, "upper((gen_random_uuid())::text)", Outcome.CONVERTED_EXACT, List.of());
		assertResult(convert(SQL_SERVER, text, MYSQL, DataType.VARCHAR, 36), "(upper(uuid()))",
				Outcome.CONVERTED_APPROXIMATE, List.of(Difference.UUID_VERSION));
	}

	@Test
	void otherProductsToSqlServerAndBetweenThem() {
		assertResult(
				convert(POSTGRES, column(DataType.UUID, null, "gen_random_uuid()"), SQL_SERVER, DataType.UUID, null),
				"newid()", Outcome.CONVERTED_EXACT, List.of());
		assertResult(convert(ORACLE, column(DataType.UUID, null, "SYS_GUID()"), SQL_SERVER, DataType.UUID, null),
				"newid()", Outcome.CONVERTED_APPROXIMATE, List.of(Difference.UUID_VERSION));
		assertResult(convert(POSTGRES_18, column(DataType.UUID, null, "uuidv7()"), SQL_SERVER, DataType.UUID, null),
				"newid()", Outcome.CONVERTED_APPROXIMATE, List.of(Difference.UUID_VERSION));
		final var lower = convert(POSTGRES, column(DataType.VARCHAR, 36, "(gen_random_uuid())::text"), SQL_SERVER,
				DataType.VARCHAR, 36);
		assertResult(lower, "lower(CONVERT(varchar(36),newid()))", Outcome.CONVERTED_EXACT, List.of());
		assertResult(convert(MYSQL, column(DataType.BINARY, 16, "uuid_to_bin(uuid(),1)"), POSTGRES_18,
				DataType.VARBINARY, null), "uuid_send(uuidv7())", Outcome.CONVERTED_EXACT, List.of());
		assertResult(convert(MYSQL, column(DataType.CHAR, 36, "uuid()"), POSTGRES, DataType.UUID, null),
				"gen_random_uuid()", Outcome.CONVERTED_APPROXIMATE, List.of(Difference.UUID_VERSION));
		assertResult(
				convert(ORACLE, column(DataType.VARCHAR, 32, "RAWTOHEX(SYS_GUID())"), POSTGRES, DataType.VARCHAR, 36),
				"upper(replace((gen_random_uuid())::text, '-', ''))", Outcome.CONVERTED_APPROXIMATE,
				List.of(Difference.UUID_VERSION));
		final var narrowed = convert(POSTGRES, column(DataType.VARCHAR, 36, "(gen_random_uuid())::text"), ORACLE,
				DataType.VARCHAR, 32);
		assertResult(narrowed, "LOWER(RAWTOHEX(SYS_GUID()))", Outcome.CONVERTED_APPROXIMATE,
				List.of(Difference.UUID_VERSION, Difference.UUID_TEXT_FORMAT));
		final var cased = convert(SQL_SERVER, column(DataType.VARCHAR, 36, "CONVERT(varchar(36),newid())"), SQLITE,
				DataType.VARCHAR, 36);
		assertEquals(List.of(Difference.UUID_TEXT_CASE), cased.differences());
	}

	@Test
	void reportsWhatCannotBeConverted() {
		final Column uuid = column(DataType.UUID, null, "newid()");
		final var old = convert(SQL_SERVER, uuid, POSTGRES_12, DataType.UUID, null);
		assertEquals(Outcome.REQUIRES_ACTION, old.outcome());
		assertEquals("DEFAULT_NO_CANDIDATE", old.diagnostics().getFirst().code());
		assertEquals("DEFAULT_NO_CANDIDATE",
				convert(SQL_SERVER, uuid, MYSQL_57, DataType.CHAR, 36).diagnostics().getFirst().code());
		final var number = convert(SQL_SERVER, uuid, POSTGRES, DataType.INT, null);
		assertEquals("DEFAULT_TARGET_TYPE", number.diagnostics().getFirst().code());
		final var shortText = convert(SQL_SERVER, uuid, POSTGRES, DataType.VARCHAR, 20);
		assertEquals("DEFAULT_TARGET_TYPE", shortText.diagnostics().getFirst().code());
		final var strict = DefaultValueMigration.convert(uuid, SQL_SERVER, column(DataType.UUID, null, null), MYSQL,
				DefaultValueMigration.Options.STRICT, null);
		assertEquals(true, strict.isBlocking());
		assertEquals(Outcome.PRESERVED, convert(SQL_SERVER_2000, uuid, SQL_SERVER, DataType.UUID, null).outcome());
	}
}
