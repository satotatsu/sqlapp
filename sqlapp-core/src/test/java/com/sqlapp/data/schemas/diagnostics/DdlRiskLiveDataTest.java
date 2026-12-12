/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.schemas.diagnostics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

import javax.sql.DataSource;

import org.hsqldb.jdbc.JDBCDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.diagnostics.DiagnosticConfigurationException;
import com.sqlapp.data.diagnostics.DiagnosticFinding;
import com.sqlapp.data.diagnostics.DiagnosticPolicy;
import com.sqlapp.data.diagnostics.DiagnosticSuppression;
import com.sqlapp.data.diagnostics.EvidenceMethod;
import com.sqlapp.data.diagnostics.LiveDataCheck;
import com.sqlapp.data.diagnostics.SeverityThreshold;
import com.sqlapp.data.diagnostics.VerificationStatus;
import com.sqlapp.data.schemas.Catalog;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.Table;

/**
 * Live-data checks against a disposable in-memory HSQLDB database.
 */
class DdlRiskLiveDataTest {

	private JDBCDataSource dataSource;

	@BeforeEach
	void createDatabase() throws SQLException {
		dataSource = new JDBCDataSource();
		dataSource.setUrl("jdbc:hsqldb:mem:ddlrisk" + UUID.randomUUID().toString().replace("-", ""));
		dataSource.setUser("SA");
		dataSource.setPassword("");
		execute("CREATE TABLE CUSTOMER (ID INT NOT NULL, NAME VARCHAR(100), AMOUNT DECIMAL(10,2), CODE INT)");
	}

	@AfterEach
	void dropDatabase() throws SQLException {
		execute("SHUTDOWN");
	}

	private void execute(final String... sqls) throws SQLException {
		try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
			for (final String sql : sqls) {
				statement.execute(sql);
			}
		}
	}

	private void rows(final String... values) throws SQLException {
		for (final String value : values) {
			execute("INSERT INTO CUSTOMER (ID, NAME, AMOUNT, CODE) VALUES (" + value + ")");
		}
	}

	static Catalog catalog(final Consumer<Table> customizer) {
		final Catalog catalog = new Catalog("PUBLIC");
		catalog.setProductName("HSQL Database Engine");
		catalog.setProductMajorVersion(2);
		catalog.setProductMinorVersion(7);
		final Schema schema = new Schema("PUBLIC");
		catalog.getSchemas().add(schema);
		final Table table = new Table("CUSTOMER");
		table.getColumns().add(new Column("ID").setDataType(DataType.INT).setNotNull(true));
		table.getColumns().add(new Column("NAME").setDataType(DataType.VARCHAR).setLength(100));
		table.getColumns().add(new Column("AMOUNT").setDataType(DataType.DECIMAL).setLength(10).setScale(2));
		table.getColumns().add(new Column("CODE").setDataType(DataType.INT));
		schema.getTables().add(table);
		customizer.accept(table);
		return catalog;
	}

	private DdlRiskResult analyze(final Consumer<Table> after) {
		return analyze(after, DiagnosticPolicy.DEFAULT, dataSource);
	}

	private DdlRiskResult analyze(final Consumer<Table> after, final DiagnosticPolicy policy, final DataSource source) {
		return DdlRiskAnalyzer.analyze(catalog(t -> {
		}), catalog(after), DdlRiskOptions.defaults().withPolicy(policy).withLiveData(new LiveDataOptions(source, 30)));
	}

	private static DiagnosticFinding finding(final DdlRiskResult result, final String ruleId) {
		final List<DiagnosticFinding> list = result.findings().stream().filter(f -> f.ruleId().equals(ruleId)).toList();
		assertEquals(1, list.size(), () -> ruleId + ": " + result.findings());
		return list.getFirst();
	}

	private static List<LiveDataCheck> checks(final DdlRiskResult result, final String ruleId) {
		return result.liveData().checks().stream().filter(c -> c.ruleId().equals(ruleId)).toList();
	}

	@Test
	void setNotNullFailsWithNullRowsAndFailsThePolicyWhateverTheSeverity() throws SQLException {
		rows("1, NULL, 1.00, 1", "2, 'b', 2.00, 2");
		final DdlRiskResult result = analyze(t -> t.getColumns().get("NAME").setNotNull(true));
		final DiagnosticFinding finding = finding(result, "DDL004");
		assertEquals(VerificationStatus.FAILED, finding.liveDataVerification());
		assertEquals(EvidenceMethod.STATIC_SCHEMA, finding.evidence());
		assertEquals(finding.defaultSeverity(), finding.effectiveSeverity());
		final LiveDataCheck check = checks(result, "DDL004").getFirst();
		assertEquals("NULL_COUNT", check.kind());
		assertEquals(EvidenceMethod.LIVE_DATA, check.evidence());
		assertEquals(Map.of("violatingRows", 1L), check.counts());
		assertEquals("SELECT COUNT(*) FROM PUBLIC.CUSTOMER WHERE NAME IS NULL", check.sql());
		assertFalse(result.policyPassed(), result.policyResult()::toString);
		assertTrue(result.policyResult().reasons().getFirst().contains("live-data"));
		assertEquals(VerificationStatus.FAILED, result.coverage().liveDataVerification());
		assertFalse(result.coverage().uncheckedCategories().contains("LIVE_DATA"));
		assertEquals(1, result.summary().findingsByLiveDataVerification().get(VerificationStatus.FAILED));
		final DdlRiskLiveData.Conditions conditions = result.liveData().conditions();
		assertEquals("HSQL Database Engine", conditions.productName());
		assertNotNull(conditions.checkedAt());
		assertTrue(conditions.warnings().isEmpty(), conditions.warnings()::toString);
	}

	@Test
	void passedDoesNotChangeTheStaticDiagnosis() throws SQLException {
		rows("1, 'a', 1.00, 1");
		final Consumer<Table> change = t -> t.getColumns().get("NAME").setNotNull(true);
		final DdlRiskResult offline = DdlRiskAnalyzer.analyze(catalog(t -> {
		}), catalog(change));
		final DdlRiskResult live = analyze(change);
		assertEquals(VerificationStatus.PASSED, finding(live, "DDL004").liveDataVerification());
		assertEquals(offline.evaluations(), live.evaluations());
		assertEquals(offline.changes(), live.changes());
		assertEquals(finding(offline, "DDL004").effectiveSeverity(), finding(live, "DDL004").effectiveSeverity());
		assertTrue(live.policyPassed());
		assertEquals(DdlRiskLiveData.NOT_PERFORMED, offline.liveData());
		assertEquals(VerificationStatus.NOT_PERFORMED, finding(offline, "DDL004").liveDataVerification());
	}

	@Test
	void passedDoesNotPassAPolicyThatTheStaticDiagnosisFails() throws SQLException {
		final DdlRiskResult result = analyze(t -> t.getColumns().get("NAME").setNotNull(true),
				new DiagnosticPolicy(SeverityThreshold.WARNING, false, Map.of(), List.of()), dataSource);
		assertEquals(VerificationStatus.PASSED, finding(result, "DDL004").liveDataVerification());
		assertFalse(result.policyPassed());
	}

	@Test
	void uniqueKeyDuplicates() throws SQLException {
		final Consumer<Table> unique = t -> t.getConstraints().addUniqueConstraint("UK_CODE",
				t.getColumns().get("CODE"));
		rows("1, 'a', 1.00, 1", "2, 'b', 2.00, 2");
		assertEquals(VerificationStatus.PASSED, finding(analyze(unique), "DDL005").liveDataVerification());
		rows("3, 'c', 3.00, NULL", "4, 'd', 4.00, NULL");
		final DdlRiskResult nulls = analyze(unique);
		assertEquals(VerificationStatus.INDETERMINATE, finding(nulls, "DDL005").liveDataVerification());
		assertEquals(Map.of("duplicateGroups", 0L, "duplicateGroupsWithNull", 1L),
				checks(nulls, "DDL005").getFirst().counts());
		assertTrue(nulls.policyPassed());
		rows("5, 'e', 5.00, 1");
		final DdlRiskResult duplicates = analyze(unique);
		assertEquals(VerificationStatus.FAILED, finding(duplicates, "DDL005").liveDataVerification());
		assertFalse(duplicates.policyPassed());
	}

	@Test
	void primaryKeyFailsOnNullKeys() throws SQLException {
		rows("1, 'a', 1.00, NULL");
		final DdlRiskResult result = analyze(
				t -> t.getConstraints().addPrimaryKeyConstraint("PK_CUSTOMER", t.getColumns().get("CODE")));
		final List<LiveDataCheck> checks = checks(result, "DDL005");
		assertEquals(List.of("NULL_COUNT", "DUPLICATE_COUNT"), checks.stream().map(LiveDataCheck::kind).toList());
		assertEquals(VerificationStatus.FAILED, checks.get(0).status());
		assertEquals(VerificationStatus.PASSED, checks.get(1).status());
		assertEquals(VerificationStatus.FAILED, finding(result, "DDL005").liveDataVerification());
	}

	@Test
	void uniqueIndexOnAnExpressionOrAPredicateIsNotEvaluated() throws SQLException {
		rows("1, 'a', 1.00, 1");
		final DdlRiskResult partial = analyze(
				t -> t.getIndexes().add("IX_CODE", true, t.getColumns().get("CODE")).setWhere("CODE > 0"));
		final LiveDataCheck check = checks(partial, "DDL005").getFirst();
		assertEquals(VerificationStatus.INDETERMINATE, check.status());
		assertNull(check.sql());
	}

	@Test
	void notNullColumnAdditionUsesTheRowCount() throws SQLException {
		final Consumer<Table> add = t -> t.getColumns()
				.add(new Column("STATUS").setDataType(DataType.INT).setNotNull(true));
		final DdlRiskResult empty = analyze(add);
		assertEquals(VerificationStatus.PASSED, finding(empty, "DDL006").liveDataVerification());
		rows("1, 'a', 1.00, 1");
		final DdlRiskResult filled = analyze(add);
		assertEquals(VerificationStatus.FAILED, finding(filled, "DDL006").liveDataVerification());
		assertEquals(Map.of("rows", 1L), checks(filled, "DDL006").getFirst().counts());
	}

	@Test
	void decimalIntegerDigitsAndScale() throws SQLException {
		final Consumer<Table> shrink = t -> t.getColumns().get("AMOUNT").setLength(5).setScale(1);
		rows("1, 'a', 1.20, 1");
		DdlRiskResult result = analyze(shrink);
		assertEquals(List.of("VALUE_RANGE", "SCALE_LOSS"),
				checks(result, "DDL003").stream().map(LiveDataCheck::kind).toList());
		assertEquals(VerificationStatus.PASSED, finding(result, "DDL003").liveDataVerification());
		rows("2, 'b', 1.25, 2");
		result = analyze(shrink);
		assertEquals(List.of(VerificationStatus.PASSED, VerificationStatus.FAILED),
				checks(result, "DDL003").stream().map(LiveDataCheck::status).toList());
		execute("DELETE FROM CUSTOMER WHERE ID = 2");
		rows("3, 'c', 12345.00, 3");
		result = analyze(shrink);
		assertEquals(List.of(VerificationStatus.FAILED, VerificationStatus.PASSED),
				checks(result, "DDL003").stream().map(LiveDataCheck::status).toList());
	}

	@Test
	void integerRange() throws SQLException {
		final Consumer<Table> narrow = t -> t.getColumns().get("CODE").setDataType(DataType.SMALLINT);
		rows("1, 'a', 1.00, 32767");
		assertEquals(VerificationStatus.PASSED, finding(analyze(narrow), "DDL003").liveDataVerification());
		rows("2, 'b', 1.00, 32768");
		final DdlRiskResult result = analyze(narrow);
		assertEquals(VerificationStatus.FAILED, finding(result, "DDL003").liveDataVerification());
		assertEquals("SELECT COUNT(*) FROM PUBLIC.CUSTOMER WHERE CODE < -32768 OR CODE > 32767",
				checks(result, "DDL003").getFirst().sql());
	}

	@Test
	void unsupportedChecksAreIndeterminateWithoutAQuery() throws SQLException {
		rows("1, 'a', 1.00, 1");
		// Shared core has no dialect for HSQLDB, so no character length function.
		final DdlRiskResult length = analyze(t -> t.getColumns().get("NAME").setLength(10));
		final LiveDataCheck check = checks(length, "DDL003").getFirst();
		assertEquals("MAX_LENGTH", check.kind());
		assertEquals(VerificationStatus.INDETERMINATE, check.status());
		assertNull(check.sql());
		final DdlRiskResult family = analyze(t -> t.getColumns().get("NAME").setDataType(DataType.INT).setLength(null));
		assertEquals("CONVERTIBILITY", checks(family, "DDL003").getFirst().kind());
		assertEquals(VerificationStatus.INDETERMINATE, finding(family, "DDL003").liveDataVerification());
		assertTrue(family.policyPassed());
	}

	@Test
	void dropRulesAreNotChecked() throws SQLException {
		rows("1, 'a', 1.00, 1");
		final DdlRiskResult result = analyze(t -> t.getColumns().remove("CODE"));
		assertEquals(VerificationStatus.NOT_PERFORMED, finding(result, "DDL002").liveDataVerification());
		assertTrue(result.liveData().performed());
		assertTrue(result.liveData().checks().isEmpty());
	}

	@Test
	void suppressedLiveFailureAndDisabledConditionDoNotFail() throws SQLException {
		rows("1, NULL, 1.00, 1");
		final Consumer<Table> change = t -> t.getColumns().get("NAME").setNotNull(true);
		final DiagnosticSuppression suppression = new DiagnosticSuppression("name-not-null", "DDL004",
				new com.sqlapp.data.diagnostics.DiagnosticTarget("PUBLIC", "PUBLIC", "COLUMN", "CUSTOMER", "NAME"),
				"Filled by the migration script before the DDL");
		final DdlRiskResult suppressed = analyze(change,
				new DiagnosticPolicy(SeverityThreshold.ERROR, false, Map.of(), List.of(suppression)), dataSource);
		assertEquals(VerificationStatus.FAILED, finding(suppressed, "DDL004").liveDataVerification());
		assertTrue(finding(suppressed, "DDL004").isSuppressed());
		assertTrue(suppressed.policyPassed(), suppressed.policyResult()::toString);
		final DdlRiskResult disabled = analyze(change, DiagnosticPolicy.DEFAULT.withFailOnLiveDataFailure(false),
				dataSource);
		assertTrue(disabled.policyPassed());
	}

	@Test
	void anotherProductIsAConfigurationError() {
		final Catalog before = catalog(t -> {
		});
		before.setProductName("PostgreSQL");
		final Catalog after = catalog(t -> t.getColumns().get("NAME").setNotNull(true));
		after.setProductName("PostgreSQL");
		assertThrows(DiagnosticConfigurationException.class, () -> DdlRiskAnalyzer.analyze(before, after,
				DdlRiskOptions.defaults().withLiveData(LiveDataOptions.of(dataSource))));
	}

	@Test
	void anotherVersionIsAWarning() {
		final Catalog before = catalog(t -> {
		});
		before.setProductMajorVersion(3);
		final Catalog after = catalog(t -> t.getColumns().get("NAME").setNotNull(true));
		after.setProductMajorVersion(3);
		final DdlRiskResult result = DdlRiskAnalyzer.analyze(before, after,
				DdlRiskOptions.defaults().withLiveData(LiveDataOptions.of(dataSource)));
		assertEquals(1, result.liveData().conditions().warnings().size());
	}

	private static void addRegion(final Table table) {
		final Table region = new Table("REGION");
		region.getColumns().add(new Column("A").setDataType(DataType.INT));
		region.getColumns().add(new Column("B").setDataType(DataType.INT));
		table.getSchema().getTables().add(region);
	}

	private static Consumer<Table> foreignKey(final String match, final String... columns) {
		return t -> {
			addRegion(t);
			final Table region = t.getSchema().getTables().get("REGION");
			final Column[] child = java.util.Arrays.stream(columns).map(c -> t.getColumns().get(c))
					.toArray(Column[]::new);
			final Column[] parent = java.util.Arrays.copyOf(
					new Column[] { region.getColumns().get("A"), region.getColumns().get("B") }, columns.length);
			final com.sqlapp.data.schemas.ForeignKeyConstraint fk = t.getConstraints()
					.addForeignKeyConstraint("FK_REGION", child, parent);
			if (match != null) {
				fk.setMatchOption(com.sqlapp.data.schemas.ForeignKeyConstraint.MatchOption.parse(match));
			}
		};
	}

	private DdlRiskResult analyzeFrom(final Consumer<Table> before, final Consumer<Table> after) {
		return DdlRiskAnalyzer.analyze(catalog(before), catalog(after),
				DdlRiskOptions.defaults().withLiveData(new LiveDataOptions(dataSource, 30)));
	}

	@Test
	void foreignKeyOrphansWithASingleKey() throws SQLException {
		execute("CREATE TABLE REGION (A INT, B INT)", "INSERT INTO REGION VALUES (1, 10)");
		rows("1, 'a', 1.00, 1", "2, 'b', 2.00, NULL");
		final DdlRiskResult passed = analyzeFrom(DdlRiskLiveDataTest::addRegion, foreignKey(null, "CODE"));
		assertEquals(VerificationStatus.PASSED, finding(passed, "DDL007").liveDataVerification());
		assertEquals(Map.of("violatingRows", 0L), checks(passed, "DDL007").getFirst().counts());
		assertTrue(passed.policyPassed());
		rows("3, 'c', 3.00, 2", "4, 'd', 4.00, 3");
		final DdlRiskResult failed = analyzeFrom(DdlRiskLiveDataTest::addRegion, foreignKey(null, "CODE"));
		final LiveDataCheck check = checks(failed, "DDL007").getFirst();
		assertEquals("ORPHAN_COUNT", check.kind());
		assertEquals(VerificationStatus.FAILED, check.status());
		assertEquals(Map.of("violatingRows", 2L), check.counts());
		assertTrue(check.sql().contains("NOT EXISTS"), check.sql());
		assertFalse(failed.policyPassed());
	}

	@Test
	void foreignKeyCompositeKeyUnderSimpleAndFull() throws SQLException {
		execute("CREATE TABLE REGION (A INT, B INT)", "INSERT INTO REGION VALUES (1, 10)");
		execute("ALTER TABLE CUSTOMER ALTER COLUMN ID SET NULL");
		rows("1, 'a', 1.00, 10", "1, 'b', 2.00, NULL", "NULL, 'c', 3.00, NULL");
		final DdlRiskResult simple = analyzeFrom(DdlRiskLiveDataTest::addRegion, foreignKey("SIMPLE", "ID", "CODE"));
		assertEquals(Map.of("violatingRows", 0L), checks(simple, "DDL007").getFirst().counts());
		assertEquals(VerificationStatus.PASSED, finding(simple, "DDL007").liveDataVerification());
		final DdlRiskResult full = analyzeFrom(DdlRiskLiveDataTest::addRegion, foreignKey("FULL", "ID", "CODE"));
		assertEquals(Map.of("violatingRows", 1L), checks(full, "DDL007").getFirst().counts());
		assertEquals(VerificationStatus.FAILED, finding(full, "DDL007").liveDataVerification());
		rows("2, 'd', 4.00, 10");
		final DdlRiskResult orphan = analyzeFrom(DdlRiskLiveDataTest::addRegion, foreignKey(null, "ID", "CODE"));
		assertEquals(Map.of("violatingRows", 1L), checks(orphan, "DDL007").getFirst().counts());
	}

	@Test
	void foreignKeyToANewTableCountsTheKeys() throws SQLException {
		final DdlRiskResult empty = analyze(foreignKey(null, "CODE"));
		assertEquals(VerificationStatus.PASSED, finding(empty, "DDL007").liveDataVerification());
		rows("1, 'a', 1.00, NULL", "2, 'b', 2.00, 5");
		final DdlRiskResult filled = analyze(foreignKey(null, "CODE"));
		final LiveDataCheck check = checks(filled, "DDL007").getFirst();
		assertEquals(VerificationStatus.FAILED, check.status());
		assertEquals(Map.of("violatingRows", 1L), check.counts());
		assertFalse(check.sql().contains("REGION"), check.sql());
	}

	@Test
	void foreignKeyMatchPartialAndNotEnforcedConstraints() throws SQLException {
		execute("CREATE TABLE REGION (A INT, B INT)");
		rows("1, 'a', 1.00, 1");
		final DdlRiskResult partial = analyzeFrom(DdlRiskLiveDataTest::addRegion, foreignKey("PARTIAL", "CODE"));
		final LiveDataCheck check = checks(partial, "DDL007").getFirst();
		assertEquals(VerificationStatus.INDETERMINATE, check.status());
		assertNull(check.sql());
		final DdlRiskResult notEnforced = analyzeFrom(DdlRiskLiveDataTest::addRegion,
				foreignKey(null, "CODE").andThen(t -> t.getConstraints().get("FK_REGION").setEnforced(false)));
		assertTrue(notEnforced.findings().isEmpty(), notEnforced.findings()::toString);
		assertTrue(checks(notEnforced, "DDL007").isEmpty());
	}

	@Test
	void checkConstraintViolations() throws SQLException {
		final Consumer<Table> check = t -> t.getConstraints().addCheckConstraint("CK_AMOUNT", "AMOUNT > 0");
		rows("1, 'a', NULL, 1");
		final DdlRiskResult nullOnly = analyze(check);
		assertEquals(VerificationStatus.PASSED, finding(nullOnly, "DDL008").liveDataVerification());
		rows("2, 'b', 2.00, 2");
		assertEquals(VerificationStatus.PASSED, finding(analyze(check), "DDL008").liveDataVerification());
		rows("3, 'c', -1.00, 3", "4, 'd', 0, 4");
		final DdlRiskResult failed = analyze(check);
		final LiveDataCheck result = checks(failed, "DDL008").getFirst();
		assertEquals("CHECK_VIOLATION_COUNT", result.kind());
		assertEquals(VerificationStatus.FAILED, result.status());
		assertEquals(Map.of("violatingRows", 2L), result.counts());
		assertTrue(result.sql().endsWith("WHERE NOT (AMOUNT > 0)"), result.sql());
		assertFalse(failed.policyPassed());
	}

	@Test
	void checkExpressionThatCannotRunIsIndeterminate() throws SQLException {
		rows("1, 'a', 1.00, 1");
		final DdlRiskResult result = analyze(
				t -> t.getConstraints().addCheckConstraint("CK_AMOUNT", "NO_SUCH_FUNCTION(AMOUNT) > 0"));
		final LiveDataCheck check = checks(result, "DDL008").getFirst();
		assertEquals(VerificationStatus.INDETERMINATE, check.status());
		assertTrue(check.reason().contains("SQLState"), check.reason());
		assertNotNull(check.sql());
	}

	@Test
	void checkOnAMissingTableIsAnExecutionFailure() throws SQLException {
		execute("DROP TABLE CUSTOMER");
		assertThrows(DdlRiskLiveDataException.class,
				() -> analyze(t -> t.getConstraints().addCheckConstraint("CK_AMOUNT", "AMOUNT > 0")));
	}

	@Test
	void missingTableIsAnExecutionFailure() throws SQLException {
		execute("DROP TABLE CUSTOMER");
		assertThrows(DdlRiskLiveDataException.class, () -> analyze(t -> t.getColumns().get("NAME").setNotNull(true)));
	}

	@Test
	void timeoutIsIndeterminate() {
		final DataSource timingOut = (DataSource) Proxy.newProxyInstance(getClass().getClassLoader(),
				new Class<?>[] { DataSource.class }, (proxy, method, args) -> {
					final Object value = invoke(method, dataSource, args);
					if (!"getConnection".equals(method.getName())) {
						return value;
					}
					final Connection connection = (Connection) value;
					return Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] { Connection.class },
							(p, m, a) -> {
								if ("createStatement".equals(m.getName())) {
									final Statement statement = (Statement) invoke(m, connection, a);
									return Proxy.newProxyInstance(getClass().getClassLoader(),
											new Class<?>[] { Statement.class }, (sp, sm, sa) -> {
												if ("executeQuery".equals(sm.getName())) {
													throw new SQLTimeoutException("timed out");
												}
												return invoke(sm, statement, sa);
											});
								}
								return invoke(m, connection, a);
							});
				});
		final DdlRiskResult result = analyze(t -> t.getColumns().get("NAME").setNotNull(true), DiagnosticPolicy.DEFAULT,
				timingOut);
		final LiveDataCheck check = checks(result, "DDL004").getFirst();
		assertEquals(VerificationStatus.INDETERMINATE, check.status());
		assertTrue(check.reason().contains("timed out"));
		assertTrue(result.policyPassed());
	}

	private static Object invoke(final java.lang.reflect.Method method, final Object target, final Object[] args)
			throws Throwable {
		try {
			return method.invoke(target, args);
		} catch (final InvocationTargetException e) {
			throw e.getCause();
		}
	}
}
