/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.schemas.diagnostics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.diagnostics.ConfigurationDiagnostic;
import com.sqlapp.data.diagnostics.DiagnosticConfigurationException;
import com.sqlapp.data.diagnostics.DiagnosticFinding;
import com.sqlapp.data.diagnostics.DiagnosticPolicy;
import com.sqlapp.data.diagnostics.DiagnosticScope;
import com.sqlapp.data.diagnostics.DiagnosticSeverity;
import com.sqlapp.data.diagnostics.DiagnosticSuppression;
import com.sqlapp.data.diagnostics.DiagnosticTarget;
import com.sqlapp.data.diagnostics.RuleEvaluation;
import com.sqlapp.data.diagnostics.RuleOutcome;
import com.sqlapp.data.diagnostics.SeverityThreshold;
import com.sqlapp.data.diagnostics.VerificationStatus;
import com.sqlapp.data.schemas.CharacterSemantics;
import com.sqlapp.data.schemas.Catalog;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.Table;

class DdlRiskAnalyzerTest {

	static Catalog catalog(final Consumer<Table> customizer) {
		final Catalog catalog = new Catalog("app");
		catalog.setProductName("PostgreSQL");
		catalog.setProductMajorVersion(16);
		final Schema schema = new Schema("public");
		catalog.getSchemas().add(schema);
		final Table table = new Table("customer");
		table.getColumns().add(new Column("id").setDataType(DataType.INT).setNotNull(true));
		table.getColumns().add(new Column("name").setDataType(DataType.VARCHAR).setLength(100));
		table.getColumns().add(new Column("amount").setDataType(DataType.DECIMAL).setLength(10).setScale(2));
		schema.getTables().add(table);
		customizer.accept(table);
		return catalog;
	}

	static DdlRiskResult analyze(final Consumer<Table> after) {
		return DdlRiskAnalyzer.analyze(catalog(t -> {
		}), catalog(after));
	}

	static RuleEvaluation only(final DdlRiskResult result, final String ruleId) {
		final List<RuleEvaluation> list = result.evaluations().stream().filter(e -> e.ruleId().equals(ruleId)).toList();
		assertEquals(1, list.size(), () -> "evaluations of " + ruleId + ": " + result.evaluations());
		return list.getFirst();
	}

	static RuleOutcome typeOutcome(final Consumer<Column> change) {
		return only(analyze(t -> change.accept(t.getColumns().get("amount"))), "DDL003").outcome();
	}

	@Test
	void unchangedSchemaHasNoChanges() {
		final DdlRiskResult result = analyze(t -> {
		});
		assertTrue(result.changes().isEmpty());
		assertTrue(result.policyPassed());
		assertEquals(VerificationStatus.NOT_PERFORMED, result.coverage().liveDataVerification());
		assertEquals("NOT_CHECKED_NONE_LISTED", result.coverage().handwrittenSqlStatus());
	}

	@Test
	void droppedTableIsAnErrorThatFailsTheDefaultPolicy() {
		final DdlRiskResult result = DdlRiskAnalyzer.analyze(catalog(t -> {
		}), catalog(t -> t.getParent().remove(t)));
		final DiagnosticFinding finding = result.findings().getFirst();
		assertEquals("DDL001", finding.ruleId());
		assertEquals(new DiagnosticTarget("app", "public", "TABLE", null, "customer"), finding.target());
		assertEquals(DiagnosticSeverity.ERROR, finding.effectiveSeverity());
		assertTrue(finding.requiresLiveData());
		assertEquals(VerificationStatus.NOT_PERFORMED, finding.liveDataVerification());
		assertFalse(result.policyPassed());
	}

	@Test
	void newTableIsOutOfScopeAsANewObject() {
		final DdlRiskResult result = DdlRiskAnalyzer.analyze(catalog(t -> {
		}), catalog(t -> {
			final Table orders = new Table("orders");
			orders.getColumns().add(new Column("id").setDataType(DataType.INT).setNotNull(true));
			t.getParent().add(orders);
		}));
		assertEquals(1, result.changes().size());
		final SchemaChange change = result.changes().getFirst();
		assertEquals(SchemaChangeKind.ADD_TABLE, change.kind());
		assertEquals(DiagnosticScope.OUT_OF_SCOPE, change.scope());
		assertEquals(OutOfScopeReason.NEW_OBJECT, change.outOfScopeReason());
		assertTrue(result.evaluations().isEmpty());
		assertEquals(1, result.summary().outOfScopeByReason().get(OutOfScopeReason.NEW_OBJECT));
	}

	@Test
	void droppedColumnIsDetected() {
		final DdlRiskResult result = analyze(t -> t.getColumns().remove("amount"));
		final DiagnosticFinding finding = result.findings().getFirst();
		assertEquals("DDL002", finding.ruleId());
		assertEquals(new DiagnosticTarget("app", "public", "COLUMN", "customer", "amount"), finding.target());
	}

	@Test
	void decimalComparisonUsesIntegerAndFractionalDigits() {
		assertEquals(RuleOutcome.NO_RISK_DETECTED, typeOutcome(c -> c.setLength(12).setScale(2)));
		assertEquals(RuleOutcome.NO_RISK_DETECTED, typeOutcome(c -> c.setLength(11).setScale(3)));
		// DECIMAL(10,2) has 8 integer digits; DECIMAL(11,4) has only 7.
		assertEquals(RuleOutcome.RISK_DETECTED, typeOutcome(c -> c.setLength(11).setScale(4)));
		assertEquals(RuleOutcome.RISK_DETECTED, typeOutcome(c -> c.setScale(1)));
		final DdlRiskResult defaultPrecision = DdlRiskAnalyzer.analyze(
				catalog(t -> t.getColumns().add(new Column("rate").setDataType(DataType.NUMERIC))),
				catalog(t -> t.getColumns().add(new Column("rate").setDataType(DataType.NUMERIC).setLength(5))));
		assertEquals(RuleOutcome.INDETERMINATE, only(defaultPrecision, "DDL003").outcome());
	}

	@Test
	void timestampPrecisionIsTheLength() {
		final DdlRiskResult result = DdlRiskAnalyzer.analyze(
				catalog(t -> t.getColumns().add(new Column("at").setDataType(DataType.TIMESTAMP).setLength(6))),
				catalog(t -> t.getColumns().add(new Column("at").setDataType(DataType.TIMESTAMP).setLength(3))));
		assertEquals(RuleOutcome.RISK_DETECTED, only(result, "DDL003").outcome());
	}

	@Test
	void integerRangesAndSigns() {
		assertEquals(RuleOutcome.NO_RISK_DETECTED,
				only(analyze(t -> t.getColumns().get("id").setDataType(DataType.BIGINT)), "DDL003").outcome());
		assertEquals(RuleOutcome.RISK_DETECTED,
				only(analyze(t -> t.getColumns().get("id").setDataType(DataType.SMALLINT)), "DDL003").outcome());
		assertEquals(RuleOutcome.RISK_DETECTED,
				only(analyze(t -> t.getColumns().get("id").setDataType(DataType.UINT)), "DDL003").outcome());
		// TINYINT is signed in some products and unsigned in others.
		assertEquals(RuleOutcome.INDETERMINATE,
				only(analyze(t -> t.getColumns().get("id").setDataType(DataType.TINYINT)), "DDL003").outcome());
	}

	@Test
	void crossFamilyChangesAreRisks() {
		assertEquals(RuleOutcome.RISK_DETECTED,
				only(analyze(t -> t.getColumns().get("name").setDataType(DataType.INT).setLength((Number) null)),
						"DDL003").outcome());
		final DdlRiskResult timestamp = DdlRiskAnalyzer.analyze(
				catalog(t -> t.getColumns().add(new Column("at").setDataType(DataType.TIMESTAMP))),
				catalog(t -> t.getColumns().add(new Column("at").setDataType(DataType.DATE))));
		assertEquals(RuleOutcome.RISK_DETECTED, only(timestamp, "DDL003").outcome());
		final DdlRiskResult unknown = DdlRiskAnalyzer.analyze(
				catalog(t -> t.getColumns().add(new Column("doc").setDataType(DataType.JSON))),
				catalog(t -> t.getColumns().add(new Column("doc").setDataType(DataType.JSONB))));
		assertEquals(RuleOutcome.INDETERMINATE, only(unknown, "DDL003").outcome());
	}

	@Test
	void characterLengthAndUnits() {
		assertEquals(RuleOutcome.NO_RISK_DETECTED,
				only(analyze(t -> t.getColumns().get("name").setLength(200)), "DDL003").outcome());
		assertEquals(RuleOutcome.RISK_DETECTED,
				only(analyze(t -> t.getColumns().get("name").setLength(50)), "DDL003").outcome());
		assertEquals(RuleOutcome.INDETERMINATE,
				only(analyze(t -> t.getColumns().get("name").setCharacterSemantics(CharacterSemantics.Byte)), "DDL003")
						.outcome());
		assertEquals(RuleOutcome.NO_RISK_DETECTED,
				only(analyze(t -> t.getColumns().get("name").setDataType(DataType.CLOB).setLength((Number) null)),
						"DDL003").outcome());
	}

	@Test
	void setNotNullOnExistingColumnIsDetectedWithTheTypeRuleOnTheSameChange() {
		final DdlRiskResult result = analyze(t -> t.getColumns().get("name").setNotNull(true).setLength(50));
		assertEquals(1, result.changes().size());
		assertEquals(2, result.evaluations().size());
		assertEquals(RuleOutcome.RISK_DETECTED, only(result, "DDL004").outcome());
		assertEquals(RuleOutcome.RISK_DETECTED, only(result, "DDL003").outcome());
	}

	@Test
	void riskAndIndeterminateCanCoexistOnOneChange() {
		final DdlRiskResult result = analyze(
				t -> t.getColumns().get("name").setNotNull(true).setCharacterSemantics(CharacterSemantics.Byte));
		assertEquals(RuleOutcome.INDETERMINATE, only(result, "DDL003").outcome());
		assertEquals(RuleOutcome.RISK_DETECTED, only(result, "DDL004").outcome());
		assertEquals(1, result.summary().outcomes().get(RuleOutcome.INDETERMINATE));
		assertEquals(1, result.summary().outcomes().get(RuleOutcome.RISK_DETECTED));
	}

	static RuleOutcome addNotNull(final Consumer<Column> customizer) {
		return only(analyze(t -> {
			final Column column = new Column("added").setNotNull(true);
			customizer.accept(column);
			t.getColumns().add(column);
		}), "DDL006").outcome();
	}

	@Test
	void notNullColumnAdditionByDefaultKind() {
		assertEquals(RuleOutcome.RISK_DETECTED, addNotNull(c -> c.setDataType(DataType.INT)));
		assertEquals(RuleOutcome.NO_RISK_DETECTED, addNotNull(c -> c.setDataType(DataType.INT).setDefaultValue("0")));
		assertEquals(RuleOutcome.NO_RISK_DETECTED,
				addNotNull(c -> c.setDataType(DataType.INT).setDefaultValue("((0))")));
		assertEquals(RuleOutcome.RISK_DETECTED, addNotNull(c -> c.setDataType(DataType.INT).setDefaultValue("NULL")));
		assertEquals(RuleOutcome.RISK_DETECTED,
				addNotNull(c -> c.setDataType(DataType.SMALLINT).setDefaultValue("70000")));
		assertEquals(RuleOutcome.INDETERMINATE,
				addNotNull(c -> c.setDataType(DataType.TIMESTAMP).setDefaultValue("CURRENT_TIMESTAMP")));
		assertEquals(RuleOutcome.INDETERMINATE, addNotNull(c -> c.setDataType(DataType.INT).setIdentity(true)));
		assertEquals(RuleOutcome.INDETERMINATE, addNotNull(c -> c.setDataType(DataType.INT).setDefaultValue("'0'")));
		assertEquals(RuleOutcome.NO_RISK_DETECTED, addNotNull(
				c -> c.setDataType(DataType.VARCHAR).setLength(10).setDefaultValue("'abc'::character varying")));
		assertEquals(RuleOutcome.RISK_DETECTED,
				addNotNull(c -> c.setDataType(DataType.VARCHAR).setLength(2).setDefaultValue("'abc'")));
		assertEquals(RuleOutcome.INDETERMINATE,
				addNotNull(c -> c.setDataType(DataType.VARCHAR).setLength(10).setDefaultValue("''")));
		assertEquals(RuleOutcome.INDETERMINATE,
				addNotNull(c -> c.setDataType(DataType.DECIMAL).setLength(5).setScale(1).setDefaultValue("1.25")));
		assertEquals(RuleOutcome.RISK_DETECTED,
				addNotNull(c -> c.setDataType(DataType.DECIMAL).setLength(5).setScale(1).setDefaultValue("12345")));
		assertEquals(RuleOutcome.NO_RISK_DETECTED,
				addNotNull(c -> c.setDataType(DataType.BOOLEAN).setDefaultValue("false")));
		assertEquals(RuleOutcome.NO_RISK_DETECTED,
				addNotNull(c -> c.setDataType(DataType.DATE).setDefaultValue("DATE '2026-01-01'")));
	}

	@Test
	void nullableColumnAdditionHasNoApplicableRule() {
		final DdlRiskResult result = analyze(
				t -> t.getColumns().add(new Column("memo").setDataType(DataType.VARCHAR).setLength(10)));
		assertEquals(OutOfScopeReason.NO_APPLICABLE_RULE, result.changes().getFirst().outOfScopeReason());
		assertTrue(result.evaluations().isEmpty());
	}

	@Test
	void uniqueConstraintAndBackingIndexAreReportedOnce() {
		final DdlRiskResult result = analyze(t -> {
			t.getConstraints().addUniqueConstraint("uk_name", t.getColumns().get("name"));
			t.getIndexes().add("uk_name", true, t.getColumns().get("name"));
		});
		final List<RuleEvaluation> evaluations = result.evaluations();
		assertEquals(2, evaluations.size(), evaluations::toString);
		assertEquals(1, result.findings().size());
		assertTrue(evaluations.stream().allMatch(e -> e.outcome() == RuleOutcome.RISK_DETECTED
				&& e.findingIds().equals(List.of(result.findings().getFirst().id()))));
	}

	@Test
	void uniqueIndexAloneAndPrimaryKeyAreDetected() {
		final DdlRiskResult index = analyze(t -> t.getIndexes().add("ix_name", true, t.getColumns().get("name")));
		assertEquals("INDEX", index.findings().getFirst().target().type());
		final DdlRiskResult nonUnique = analyze(t -> t.getIndexes().add("ix_name", t.getColumns().get("name")));
		assertTrue(nonUnique.findings().isEmpty());
		final DdlRiskResult primaryKey = analyze(
				t -> t.getConstraints().addPrimaryKeyConstraint("pk_customer", t.getColumns().get("id")));
		assertEquals("PRIMARY_KEY", primaryKey.findings().getFirst().target().type());
	}

	@Test
	void checkConstraintAdditionIsDetected() {
		final DdlRiskResult result = analyze(t -> t.getConstraints().addCheckConstraint("ck_amount", "amount > 0"));
		final RuleEvaluation evaluation = only(result, "DDL008");
		assertEquals(RuleOutcome.RISK_DETECTED, evaluation.outcome());
		assertEquals(DiagnosticSeverity.WARNING, result.findings().getFirst().defaultSeverity());
		assertEquals("CHECK_CONSTRAINT", result.findings().getFirst().target().type());
		assertEquals(4, result.rulesetVersion());
		assertFalse(result.coverage().uncheckedCategories().contains("CHECK_CONSTRAINT_ADDITION"));
		assertFalse(result.coverage().uncheckedCategories().contains("FOREIGN_KEY_ADDITION"));
	}

	private static void addRegion(final Table table) {
		final Table region = new Table("region");
		region.getColumns().add(new Column("code").setDataType(DataType.INT).setNotNull(true));
		table.getSchema().getTables().add(region);
	}

	private static Consumer<Table> foreignKey(final Consumer<com.sqlapp.data.schemas.ForeignKeyConstraint> custom) {
		return t -> {
			addRegion(t);
			final Table region = t.getSchema().getTables().get("region");
			custom.accept(t.getConstraints().addForeignKeyConstraint("fk_region", t.getColumns().get("id"),
					region.getColumns().get("code")));
		};
	}

	@Test
	void foreignKeyAdditionIsDetected() {
		final DdlRiskResult result = DdlRiskAnalyzer.analyze(catalog(DdlRiskAnalyzerTest::addRegion),
				catalog(foreignKey(fk -> {
				})));
		assertEquals(RuleOutcome.RISK_DETECTED, only(result, "DDL007").outcome());
		assertEquals(DiagnosticSeverity.WARNING, result.findings().getFirst().defaultSeverity());
		assertEquals(1, result.findings().size(), result.findings()::toString);
	}

	@Test
	void disabledOrNotEnforcedConstraintsAreNoRisk() {
		final DdlRiskResult disabled = analyze(
				t -> t.getConstraints().addCheckConstraint("ck_amount", "amount > 0").setEnable(false));
		assertEquals(RuleOutcome.NO_RISK_DETECTED, only(disabled, "DDL008").outcome());
		assertTrue(disabled.findings().isEmpty());
		final DdlRiskResult notEnforced = DdlRiskAnalyzer.analyze(catalog(DdlRiskAnalyzerTest::addRegion),
				catalog(foreignKey(fk -> fk.setEnforced(false))));
		assertEquals(RuleOutcome.NO_RISK_DETECTED, only(notEnforced, "DDL007").outcome());
		assertTrue(notEnforced.findings().isEmpty());
	}

	@Test
	void foreignKeyActionChangeAloneHasNoApplicableRule() {
		final DdlRiskResult result = DdlRiskAnalyzer.analyze(catalog(foreignKey(fk -> {
		})), catalog(foreignKey(fk -> fk.setDeleteRule(com.sqlapp.data.schemas.CascadeRule.Cascade))));
		assertTrue(result.findings().isEmpty(), result.findings()::toString);
		assertEquals(OutOfScopeReason.NO_APPLICABLE_RULE, result.changes().stream()
				.filter(c -> "fk_region".equals(c.target().name())).findFirst().orElseThrow().outOfScopeReason());
	}

	@Test
	void identifiersWithDotsStayStructured() {
		final DdlRiskResult result = DdlRiskAnalyzer.analyze(catalog(t -> t.setName("a.b")),
				catalog(t -> t.getParent().remove(t)));
		assertEquals("a.b", result.findings().getFirst().target().name());
		assertEquals("TABLE app.public.\"a.b\"", result.findings().getFirst().target().displayName());
	}

	@Test
	void policyOverridesSuppressionsAndUnusedSuppressions() {
		final DiagnosticTarget column = new DiagnosticTarget("app", "public", "COLUMN", "customer", "amount");
		final DiagnosticPolicy policy = new DiagnosticPolicy(SeverityThreshold.ERROR, false,
				Map.of("DDL003", DiagnosticSeverity.ERROR),
				List.of(new DiagnosticSuppression("drop-amount", "DDL002", column, "Retention period ended"),
						new DiagnosticSuppression("stale", "DDL001",
								new DiagnosticTarget("app", "public", "TABLE", null, "old"), "Renamed long ago")));
		final DdlRiskResult result = DdlRiskAnalyzer.analyze(catalog(t -> {
		}), catalog(t -> {
			t.getColumns().remove("amount");
			t.getColumns().get("name").setLength(10);
		}), DdlRiskOptions.defaults().withPolicy(policy));
		final DiagnosticFinding dropped = result.findings().stream().filter(f -> f.ruleId().equals("DDL002"))
				.findFirst().orElseThrow();
		assertNotNull(dropped.suppression());
		assertEquals(RuleOutcome.RISK_DETECTED, only(result, "DDL002").outcome());
		final DiagnosticFinding narrowed = result.findings().stream().filter(f -> f.ruleId().equals("DDL003"))
				.findFirst().orElseThrow();
		assertEquals(DiagnosticSeverity.WARNING, narrowed.defaultSeverity());
		assertEquals(DiagnosticSeverity.ERROR, narrowed.effectiveSeverity());
		assertNull(narrowed.suppression());
		assertEquals(1, result.summary().unusedSuppressions());
		assertEquals(ConfigurationDiagnostic.UNUSED_SUPPRESSION, result.configurationDiagnostics().getFirst().code());
		assertFalse(result.policyPassed());
		assertEquals(1, result.summary().suppressedFindings());
	}

	@Test
	void thresholdAndIndeterminateConditionsAreIndependent() {
		final Consumer<Table> change = t -> t.getColumns().get("name").setNotNull(true)
				.setCharacterSemantics(CharacterSemantics.Byte);
		for (final SeverityThreshold threshold : SeverityThreshold.values()) {
			for (final boolean failOnIndeterminate : new boolean[] { false, true }) {
				final DdlRiskResult result = DdlRiskAnalyzer.analyze(catalog(t -> {
				}), catalog(change), DdlRiskOptions.defaults()
						.withPolicy(new DiagnosticPolicy(threshold, failOnIndeterminate, Map.of(), List.of())));
				final boolean severityFails = threshold == SeverityThreshold.INFO
						|| threshold == SeverityThreshold.WARNING;
				assertEquals(!(severityFails || failOnIndeterminate), result.policyPassed(),
						threshold + " " + failOnIndeterminate);
			}
		}
	}

	@Test
	void suppressedFindingsDoNotFail() {
		final DiagnosticTarget table = new DiagnosticTarget("app", "public", "TABLE", null, "customer");
		final DdlRiskResult result = DdlRiskAnalyzer.analyze(catalog(t -> {
		}), catalog(t -> t.getParent().remove(t)),
				DdlRiskOptions.defaults().withPolicy(new DiagnosticPolicy(SeverityThreshold.INFO, false, Map.of(),
						List.of(new DiagnosticSuppression("ok", "DDL001", table, "Replaced by the orders table")))));
		assertTrue(result.policyPassed(), result.policyResult()::toString);
	}

	@Test
	void invalidPoliciesAreConfigurationErrors() {
		final DiagnosticTarget table = new DiagnosticTarget("app", "public", "TABLE", null, "customer");
		for (final DiagnosticPolicy policy : List.of(
				new DiagnosticPolicy(SeverityThreshold.ERROR, false, Map.of("DDL999", DiagnosticSeverity.ERROR),
						List.of()),
				new DiagnosticPolicy(SeverityThreshold.ERROR, false, Map.of(),
						List.of(new DiagnosticSuppression("a", "DDL001", table, " "))),
				new DiagnosticPolicy(SeverityThreshold.ERROR, false, Map.of(),
						List.of(new DiagnosticSuppression("a", "DDL001", table, "x"),
								new DiagnosticSuppression("b", "DDL001", table, "y"))),
				new DiagnosticPolicy(SeverityThreshold.ERROR, false, Map.of(),
						List.of(new DiagnosticSuppression("a", "DDL001", table, "x"),
								new DiagnosticSuppression("a", "DDL002", table, "y"))))) {
			assertThrows(DiagnosticConfigurationException.class, () -> DdlRiskAnalyzer.analyze(catalog(t -> {
			}), catalog(t -> {
			}), DdlRiskOptions.defaults().withPolicy(policy)));
		}
	}

	@Test
	void databaseConditions() {
		final Catalog missing = catalog(t -> {
		});
		missing.setProductName(null);
		final Catalog recorded = catalog(t -> {
		});
		assertThrows(DiagnosticConfigurationException.class, () -> DdlRiskAnalyzer.analyze(missing, recorded));
		final DdlRiskResult explicit = DdlRiskAnalyzer.analyze(missing, recorded,
				DdlRiskOptions.defaults().withDatabase("postgresql", "16.4"));
		assertEquals("postgresql", explicit.database().product());
		assertEquals("OPTIONS", explicit.database().source());
		assertThrows(DiagnosticConfigurationException.class,
				() -> DdlRiskAnalyzer.analyze(missing, recorded, DdlRiskOptions.defaults().withDatabase("MySQL", "8")));
		assertThrows(DiagnosticConfigurationException.class, () -> DdlRiskAnalyzer.analyze(missing, recorded,
				DdlRiskOptions.defaults().withDatabase("PostgreSQL", "15")));
		final Catalog other = catalog(t -> {
		});
		other.setProductName("MySQL");
		assertThrows(DiagnosticConfigurationException.class, () -> DdlRiskAnalyzer.analyze(recorded, other));
		assertEquals("SCHEMA", DdlRiskAnalyzer.analyze(recorded, catalog(t -> {
		})).database().source());
	}

	@Test
	void inputsAreNotModifiedAndSummaryIsRecomputable() {
		final Catalog before = catalog(t -> {
		});
		final Catalog after = catalog(t -> t.getColumns().remove("amount"));
		final Catalog beforeCopy = before.clone();
		final Catalog afterCopy = after.clone();
		final DdlRiskResult result = DdlRiskAnalyzer.analyze(before, after,
				DdlRiskOptions.defaults().withSqlFiles(List.of("V3__manual.sql")));
		assertTrue(before.diff(beforeCopy).getChangedProperties().isEmpty());
		assertTrue(after.diff(afterCopy).getChangedProperties().isEmpty());
		assertEquals(result.summary(), DdlRiskSummary.of(result.changes(), result.evaluations(), result.findings(),
				result.configurationDiagnostics(), result.coverage()));
		assertEquals(1, result.summary().sqlFilesNotAnalyzed());
		assertEquals("NOT_ANALYZED", result.coverage().handwrittenSqlStatus());
	}

	@Test
	void renamesAreDropAndAddByDefaultAndRenameOnlyWithInference() {
		final Consumer<Table> rename = t -> t.getColumns().get("name").setName("full_name");
		final DdlRiskResult byDefault = analyze(rename);
		assertEquals(List.of(SchemaChangeKind.DROP_COLUMN, SchemaChangeKind.ADD_COLUMN),
				byDefault.changes().stream().map(SchemaChange::kind).toList());
		assertEquals("DDL002", byDefault.findings().getFirst().ruleId());
		assertEquals(com.sqlapp.data.schemas.ColumnRenameDetection.NONE, byDefault.coverage().columnRenameDetection());
		final DdlRiskResult inferred = DdlRiskAnalyzer.analyze(catalog(t -> {
		}), catalog(rename),
				DdlRiskOptions.defaults().withEqualsHandler(new com.sqlapp.data.schemas.DefaultSchemaEqualsHandler()
						.setColumnRenameDetection(com.sqlapp.data.schemas.ColumnRenameDetection.INFER)));
		assertEquals(SchemaChangeKind.RENAME_COLUMN, inferred.changes().getFirst().kind());
		assertEquals("name", inferred.changes().getFirst().previousTarget().name());
		assertTrue(inferred.findings().isEmpty());
	}

	private static DdlRiskResult declared(final Consumer<Table> after,
			final com.sqlapp.data.schemas.ColumnRenameDeclaration... declarations) {
		return DdlRiskAnalyzer.analyze(catalog(t -> {
		}), catalog(after),
				DdlRiskOptions.defaults()
						.withEqualsHandler(new com.sqlapp.data.schemas.DefaultSchemaEqualsHandler()
								.setColumnRenameDetection(com.sqlapp.data.schemas.ColumnRenameDetection.EXPLICIT)
								.setColumnRenameDeclarations(
										com.sqlapp.data.schemas.ColumnRenameDeclarations.of(List.of(declarations)))));
	}

	private static com.sqlapp.data.schemas.ColumnRenameDeclaration rename(final String from, final String to) {
		return new com.sqlapp.data.schemas.ColumnRenameDeclaration("app", "public", "customer", from, to,
				"Matches the new screen");
	}

	@Test
	void declaredRenamesAreRenamesWithoutDdl002AndKeepTheTypeRules() {
		final DdlRiskResult result = declared(t -> t.getColumns().get("name").setName("full_name").setLength(50),
				rename("name", "full_name"));
		final SchemaChange change = result.changes().getFirst();
		assertEquals(SchemaChangeKind.RENAME_COLUMN, change.kind());
		assertEquals(RenameSource.DECLARED, change.renameSource());
		assertTrue(change.note().contains("Declared rename") && change.note().contains("Matches the new screen"),
				change.note());
		assertTrue(result.findings().stream().noneMatch(f -> f.ruleId().equals("DDL002")));
		assertEquals(RuleOutcome.RISK_DETECTED, only(result, "DDL003").outcome());
		assertEquals(com.sqlapp.data.schemas.ColumnRenameDetection.EXPLICIT, result.coverage().columnRenameDetection());
		final DdlRiskResult inferred = DdlRiskAnalyzer.analyze(catalog(t -> {
		}), catalog(t -> t.getColumns().get("name").setName("full_name")),
				DdlRiskOptions.defaults().withEqualsHandler(new com.sqlapp.data.schemas.DefaultSchemaEqualsHandler()
						.setColumnRenameDetection(com.sqlapp.data.schemas.ColumnRenameDetection.INFER)));
		assertEquals(RenameSource.INFERRED, inferred.changes().getFirst().renameSource());
	}

	@Test
	void staleDeclarationsAreConfigurationWarningsAndContradictionsAreErrors() {
		final DdlRiskResult result = declared(t -> {
		}, rename("missing", "other"));
		assertEquals(List.of(DdlRiskAnalyzer.RENAME_UNUSED),
				result.configurationDiagnostics().stream().map(ConfigurationDiagnostic::code).toList());
		assertEquals(DiagnosticSeverity.WARNING, result.configurationDiagnostics().getFirst().severity());
		assertTrue(result.policyPassed());
		final DdlRiskResult strict = DdlRiskAnalyzer.analyze(catalog(t -> {
		}), catalog(t -> {
		}), DdlRiskOptions.defaults()
				.withPolicy(new DiagnosticPolicy(SeverityThreshold.WARNING, false, Map.of(), List.of()))
				.withEqualsHandler(new com.sqlapp.data.schemas.DefaultSchemaEqualsHandler()
						.setColumnRenameDetection(com.sqlapp.data.schemas.ColumnRenameDetection.EXPLICIT)
						.setColumnRenameDeclarations(com.sqlapp.data.schemas.ColumnRenameDeclarations
								.of(List.of(rename("missing", "other"))))));
		assertFalse(strict.policyPassed());
		assertThrows(DiagnosticConfigurationException.class,
				() -> declared(t -> t.getColumns().add(new Column("full_name").setDataType(DataType.INT)),
						rename("name", "full_name")));
	}

	@Test
	void differentInputKindsAreRejected() {
		final Catalog catalog = catalog(t -> {
		});
		assertThrows(DdlRiskInputException.class,
				() -> DdlRiskAnalyzer.analyze(catalog, catalog.getSchemas().getFirst()));
	}

	/** customer as a table of its own (false) or as a partition of events (true). */
	static Catalog partitioned(final boolean partition) {
		return catalog(t -> {
			final Table events = new Table("events");
			events.getColumns().add(new Column("id").setDataType(DataType.INT).setNotNull(true));
			events.toPartitioning();
			events.getPartitioning().getPartitioningColumns().add("id");
			t.getParent().add(events);
			if (partition) {
				t.setPartitionParent(new Table("events").setSchemaName("public"), "1", "100");
			}
		});
	}

	static DdlRiskResult partitionChange(final boolean before, final boolean after) {
		return DdlRiskAnalyzer.analyze(partitioned(before), partitioned(after), DdlRiskOptions.defaults()
				.withEqualsHandler(new com.sqlapp.data.schemas.DefaultSchemaEqualsHandler().setComparePartitions(true)));
	}

	@Test
	void attachingATableIsAWarning() {
		final DdlRiskResult result = partitionChange(false, true);
		final DiagnosticFinding finding = result.findings().getFirst();
		assertEquals("DDL009", finding.ruleId());
		assertEquals(DiagnosticSeverity.WARNING, finding.effectiveSeverity());
		assertEquals(new DiagnosticTarget("app", "public", "TABLE", null, "customer"), finding.target());
		assertEquals(1, result.findings().size(), () -> result.findings().toString());
		final SchemaChange change = result.changes().stream()
				.filter(c -> c.kind() == SchemaChangeKind.ATTACH_PARTITION).findFirst().orElseThrow();
		assertEquals("public.events", change.after());
		assertTrue(result.changes().stream().noneMatch(c -> c.kind() == SchemaChangeKind.MODIFY_OBJECT),
				() -> result.changes().toString());
	}

	@Test
	void detachingAPartitionIsAWarning() {
		final DdlRiskResult result = partitionChange(true, false);
		assertEquals(List.of("DDL010"), result.findings().stream().map(DiagnosticFinding::ruleId).toList());
		assertEquals("public.events", result.changes().stream()
				.filter(c -> c.kind() == SchemaChangeKind.DETACH_PARTITION).findFirst().orElseThrow().before());
	}

	@Test
	void partitionsLeftOutOfTheComparisonAreNotDiagnosed() {
		final DdlRiskResult result = DdlRiskAnalyzer.analyze(partitioned(false), partitioned(true));
		assertTrue(result.findings().stream().noneMatch(f -> f.ruleId().equals("DDL009")),
				() -> result.findings().toString());
		// single-table diff with default comparePartitions = false
		final Table beforeTable = partitioned(false).getSchemas().getFirst().getTables().get("customer");
		final Table afterTable = partitioned(true).getSchemas().getFirst().getTables().get("customer");
		final DdlRiskResult singleAttach = DdlRiskAnalyzer.analyze(beforeTable, afterTable);
		assertTrue(singleAttach.findings().stream().noneMatch(f -> f.ruleId().equals("DDL009")),
				() -> singleAttach.findings().toString());
		final DdlRiskResult singleDetach = DdlRiskAnalyzer.analyze(afterTable, beforeTable);
		assertTrue(singleDetach.findings().stream().noneMatch(f -> f.ruleId().equals("DDL010")),
				() -> singleDetach.findings().toString());
		// parent newly added while comparePartitions = false
		final Catalog withoutParent = catalog(t -> {
		});
		final DdlRiskResult parentAdded = DdlRiskAnalyzer.analyze(withoutParent, partitioned(true));
		assertTrue(parentAdded.findings().stream().noneMatch(f -> f.ruleId().equals("DDL009")),
				() -> parentAdded.findings().toString());
	}

	@Test
	void sharingAPartitionFunctionThroughOneOrTwoSchemesIsAWarning() {
		final Catalog before = catalog(t -> {
			t.toPartitioning().getPartitioning().setPartitionSchemeName("ps_shared");
		});
		final com.sqlapp.data.schemas.PartitionScheme ps1 = new com.sqlapp.data.schemas.PartitionScheme("ps_shared");
		ps1.setPartitionFunctionName("pf_shared");
		before.getPartitionSchemes().add(ps1);

		// 1. New table on a second scheme referencing the same partition function
		final Catalog after = before.clone();
		final com.sqlapp.data.schemas.PartitionScheme ps2 = new com.sqlapp.data.schemas.PartitionScheme("ps_shared_2");
		ps2.setPartitionFunctionName("pf_shared");
		after.getPartitionSchemes().add(ps2);
		final Table orders = new Table("orders");
		orders.getColumns().add(new Column("id").setDataType(DataType.INT).setNotNull(true));
		orders.toPartitioning().getPartitioning().setPartitionSchemeName("ps_shared_2");
		after.getSchemas().getFirst().getTables().add(orders);

		final DdlRiskResult added = DdlRiskAnalyzer.analyze(before, after);
		assertEquals(List.of("DDL011"), added.findings().stream().map(DiagnosticFinding::ruleId).toList());
		assertEquals(DiagnosticSeverity.WARNING, added.findings().getFirst().effectiveSeverity());
		assertEquals(new DiagnosticTarget("app", "public", "TABLE", null, "orders"),
				added.findings().getFirst().target());
		assertTrue(added.changes().stream().anyMatch(c -> c.kind() == SchemaChangeKind.SHARE_PARTITION_FUNCTION));

		// 2. Unrelated change on an already-shared table does not re-emit DDL011
		final Catalog unrelated = after.clone();
		unrelated.getSchemas().getFirst().getTables().get("orders").getColumns()
				.add(new Column("note").setDataType(DataType.VARCHAR).setLength(20));
		final DdlRiskResult noRepeat = DdlRiskAnalyzer.analyze(after, unrelated);
		assertTrue(noRepeat.findings().stream().noneMatch(f -> f.ruleId().equals("DDL011")),
				() -> noRepeat.findings().toString());

		// 3. New table on its own dedicated partition function emits no DDL011
		final Catalog dedicated = before.clone();
		final com.sqlapp.data.schemas.PartitionScheme psOwn = new com.sqlapp.data.schemas.PartitionScheme("ps_own");
		psOwn.setPartitionFunctionName("pf_own");
		dedicated.getPartitionSchemes().add(psOwn);
		final Table invoices = new Table("invoices");
		invoices.getColumns().add(new Column("id").setDataType(DataType.INT).setNotNull(true));
		invoices.toPartitioning().getPartitioning().setPartitionSchemeName("ps_own");
		dedicated.getSchemas().getFirst().getTables().add(invoices);
		final DdlRiskResult ownResult = DdlRiskAnalyzer.analyze(before, dedicated);
		assertTrue(ownResult.findings().stream().noneMatch(f -> f.ruleId().equals("DDL011")),
				() -> ownResult.findings().toString());
	}
}
