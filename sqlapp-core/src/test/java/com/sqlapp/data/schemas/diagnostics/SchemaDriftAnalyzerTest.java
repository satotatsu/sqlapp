/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.schemas.diagnostics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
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
import com.sqlapp.data.schemas.Catalog;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Function;
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.Sequence;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.data.schemas.View;

class SchemaDriftAnalyzerTest {

	static Catalog catalog(final Consumer<Schema> customizer) {
		final Catalog catalog = new Catalog("app");
		catalog.setProductName("PostgreSQL");
		catalog.setProductMajorVersion(16);
		final Schema schema = new Schema("public");
		catalog.getSchemas().add(schema);
		final Table customer = new Table("customer");
		customer.getColumns().add(new Column("id").setDataType(DataType.INT).setNotNull(true));
		customer.getColumns().add(new Column("name").setDataType(DataType.VARCHAR).setLength(100));
		customer.getColumns().add(new Column("status").setDataType(DataType.INT).setDefaultValue("0"));
		customer.getConstraints().addPrimaryKeyConstraint("pk_customer", customer.getColumns().get("id"));
		customer.getConstraints().addCheckConstraint("ck_status", "status >= 0");
		customer.getIndexes().add("ix_customer_name", customer.getColumns().get("name"));
		schema.getTables().add(customer);
		final Table orders = new Table("orders");
		orders.getColumns().add(new Column("id").setDataType(DataType.INT).setNotNull(true));
		orders.getColumns().add(new Column("customer_id").setDataType(DataType.INT));
		orders.getConstraints().addPrimaryKeyConstraint("pk_orders", orders.getColumns().get("id"));
		schema.getTables().add(orders);
		orders.getConstraints().addForeignKeyConstraint("fk_orders_customer", orders.getColumns().get("customer_id"),
				customer.getColumns().get("id"));
		final View view = new View("v_customer");
		view.setStatement("SELECT id, name FROM customer");
		schema.getViews().add(view);
		final Sequence sequence = new Sequence("seq_orders");
		sequence.setIncrementBy(1);
		schema.getSequences().add(sequence);
		customizer.accept(schema);
		return catalog;
	}

	static SchemaDriftResult analyze(final Consumer<Schema> actual) {
		return SchemaDriftAnalyzer.analyze(catalog(s -> {
		}), catalog(actual));
	}

	static Table customer(final Schema schema) {
		return schema.getTables().get("customer");
	}

	static List<RuleEvaluation> evaluations(final SchemaDriftResult result, final String ruleId,
			final RuleOutcome outcome) {
		return result.evaluations().stream().filter(e -> e.ruleId().equals(ruleId) && e.outcome() == outcome)
				.toList();
	}

	static DiagnosticFinding only(final SchemaDriftResult result) {
		assertEquals(1, result.findings().size(), () -> "findings: " + result.findings());
		return result.findings().getFirst();
	}

	@Test
	void identicalSchemasMatch() {
		final SchemaDriftResult result = analyze(s -> {
		});
		assertTrue(result.findings().isEmpty(), () -> result.findings().toString());
		assertTrue(result.policyPassed());
		assertTrue(result.items().stream().allMatch(item -> item.kind() == SchemaDriftItemKind.MATCHED),
				() -> result.items().toString());
		assertTrue(result.evaluations().stream().allMatch(e -> e.outcome() == RuleOutcome.NO_RISK_DETECTED));
		// Matched objects are recorded, not omitted.
		assertTrue(result.items().stream().anyMatch(item -> item.target().type().equals("FOREIGN_KEY")));
		assertTrue(result.items().stream().anyMatch(item -> item.target().type().equals("VIEW")));
		assertTrue(result.items().stream().anyMatch(item -> item.target().type().equals("SEQUENCE")));
		assertEquals(result.items().size(), result.summary().inScopeItemsByKind().get(SchemaDriftItemKind.MATCHED));
	}

	@Test
	void missingTableIsAnErrorThatFailsTheDefaultPolicy() {
		final SchemaDriftResult result = analyze(s -> s.getTables().remove(s.getTables().get("orders")));
		final DiagnosticFinding finding = only(result);
		assertEquals("DRIFT001", finding.ruleId());
		assertEquals(new DiagnosticTarget("app", "public", "TABLE", null, "orders"), finding.target());
		assertEquals(DiagnosticSeverity.ERROR, finding.effectiveSeverity());
		assertFalse(result.policyPassed());
	}

	@Test
	void extraColumnIsAWarning() {
		final SchemaDriftResult result = analyze(
				s -> customer(s).getColumns().add(new Column("note").setDataType(DataType.VARCHAR).setLength(10)));
		final DiagnosticFinding finding = only(result);
		assertEquals("DRIFT002", finding.ruleId());
		assertEquals(new DiagnosticTarget("app", "public", "COLUMN", "customer", "note"), finding.target());
		assertEquals(DiagnosticSeverity.WARNING, finding.effectiveSeverity());
		assertTrue(result.policyPassed());
	}

	@Test
	void columnTypeDifferenceIsDetected() {
		final SchemaDriftResult result = analyze(s -> customer(s).getColumns().get("name").setLength(50));
		final DiagnosticFinding finding = only(result);
		assertEquals("DRIFT003", finding.ruleId());
		assertEquals("100", finding.provenance().get("expected.length"));
		assertEquals("50", finding.provenance().get("actual.length"));
		assertEquals(1, evaluations(result, "DRIFT004", RuleOutcome.NO_RISK_DETECTED).stream()
				.filter(e -> e.changeId().equals(finding.changeId())).count());
	}

	@Test
	void defaultTextDifferenceIsIndeterminateButMissingDefaultIsDrift() {
		final SchemaDriftResult text = analyze(s -> customer(s).getColumns().get("status").setDefaultValue("'0'::int"));
		assertTrue(text.findings().isEmpty(), () -> text.findings().toString());
		final List<RuleEvaluation> indeterminate = evaluations(text, "DRIFT004", RuleOutcome.INDETERMINATE);
		assertEquals(1, indeterminate.size());
		assertTrue(indeterminate.getFirst().note().contains("'0'::int"));
		assertTrue(text.policyPassed());
		final SchemaDriftResult strict = SchemaDriftAnalyzer.analyze(catalog(s -> {
		}), catalog(s -> customer(s).getColumns().get("status").setDefaultValue("'0'::int")),
				SchemaDriftOptions.defaults()
						.withPolicy(new DiagnosticPolicy(SeverityThreshold.ERROR, true, java.util.Map.of(), List.of())));
		assertFalse(strict.policyPassed());

		final SchemaDriftResult missing = analyze(s -> customer(s).getColumns().get("status").setDefaultValue(null));
		assertEquals("DRIFT004", only(missing).ruleId());
	}

	@Test
	void whitespaceAndEnclosingParenthesesAreNotDifferences() {
		final SchemaDriftResult result = analyze(s -> {
			customer(s).getConstraints().get("ck_status").setName("ck_status");
			((com.sqlapp.data.schemas.CheckConstraint) customer(s).getConstraints().get("ck_status"))
					.setExpression("((status  >=   0))");
			s.getViews().get("v_customer").setStatement("SELECT id,  name\nFROM customer");
		});
		assertTrue(result.findings().isEmpty(), () -> result.findings().toString());
		assertTrue(result.evaluations().stream().noneMatch(e -> e.outcome() == RuleOutcome.INDETERMINATE),
				() -> result.evaluations().toString());
		assertFalse(DriftExpressions.sameText("x = 'a  b'", "x = 'a b'"));
		assertFalse(DriftExpressions.sameText("(a) + (b)", "a) + (b"));
	}

	@Test
	void checkAndViewTextDifferencesAreIndeterminate() {
		final SchemaDriftResult result = analyze(s -> {
			((com.sqlapp.data.schemas.CheckConstraint) customer(s).getConstraints().get("ck_status"))
					.setExpression("status > -1");
			s.getViews().get("v_customer").setStatement("SELECT id FROM customer");
		});
		assertTrue(result.findings().isEmpty(), () -> result.findings().toString());
		assertEquals(1, evaluations(result, "DRIFT005", RuleOutcome.INDETERMINATE).size());
		assertEquals(1, evaluations(result, "DRIFT007", RuleOutcome.INDETERMINATE).size());
	}

	@Test
	void foreignKeyRuleDifferenceIsDetected() {
		final SchemaDriftResult result = analyze(s -> {
			final com.sqlapp.data.schemas.ForeignKeyConstraint fk = (com.sqlapp.data.schemas.ForeignKeyConstraint) s
					.getTables().get("orders").getConstraints().get("fk_orders_customer");
			fk.setDeleteRule(com.sqlapp.data.schemas.CascadeRule.Cascade);
		});
		final DiagnosticFinding finding = only(result);
		assertEquals("DRIFT005", finding.ruleId());
		assertEquals("FOREIGN_KEY", finding.target().type());
		assertEquals("orders", finding.target().parent());
	}

	@Test
	void indexDifferenceIsDetected() {
		final SchemaDriftResult result = analyze(s -> customer(s).getIndexes().get("ix_customer_name").setUnique(true));
		assertEquals("DRIFT006", only(result).ruleId());
	}

	@Test
	void sameIndexUnderAnotherNameIsReportedOnce() {
		final SchemaDriftResult result = analyze(s -> customer(s).getIndexes().get("ix_customer_name")
				.setName("customer_name_idx"));
		final DiagnosticFinding finding = only(result);
		assertEquals("DRIFT009", finding.ruleId());
		assertEquals(DiagnosticSeverity.INFO, finding.effectiveSeverity());
		final SchemaDriftItem item = result.items().stream().filter(i -> i.itemId().equals(finding.changeId()))
				.findFirst().orElseThrow();
		assertEquals(SchemaDriftItemKind.NAME_DIFFERS, item.kind());
		assertEquals("ix_customer_name", item.target().name());
		assertEquals("customer_name_idx", item.actualTarget().name());
	}

	@Test
	void ambiguousRenameCandidatesAreMissingAndExtra() {
		final SchemaDriftResult result = analyze(s -> {
			final Table table = customer(s);
			table.getIndexes().get("ix_customer_name").setName("a_idx");
			table.getIndexes().add("b_idx", table.getColumns().get("name"));
		});
		assertEquals(List.of("DRIFT001", "DRIFT002", "DRIFT002"),
				result.findings().stream().map(DiagnosticFinding::ruleId).sorted().toList());
	}

	@Test
	void sequenceAttributeDifferenceIsDetectedButCurrentValueIsNot() {
		final SchemaDriftResult current = analyze(s -> s.getSequences().get("seq_orders").setLastValue(100));
		assertTrue(current.findings().isEmpty(), () -> current.findings().toString());
		final SchemaDriftResult result = analyze(s -> s.getSequences().get("seq_orders").setIncrementBy(10));
		assertEquals("DRIFT008", only(result).ruleId());
	}

	@Test
	void unsetCatalogOfTheExpectedInputIsNotADifference() {
		final SchemaDriftResult result = analyze(s -> s.getTables().forEach(t -> t.getColumns()
				.forEach(c -> c.setRemarks(null))));
		assertTrue(result.findings().isEmpty());
		final Catalog expected = catalog(s -> {
		});
		final Catalog actual = catalog(s -> {
			final com.sqlapp.data.schemas.ForeignKeyConstraint fk = (com.sqlapp.data.schemas.ForeignKeyConstraint) s
					.getTables().get("orders").getConstraints().get("fk_orders_customer");
			fk.setRelatedTableSchemaName("public");
		});
		final SchemaDriftResult qualified = SchemaDriftAnalyzer.analyze(expected, actual);
		assertTrue(qualified.findings().isEmpty(), () -> qualified.findings().toString());
	}

	@Test
	void remarksAreInfo() {
		final SchemaDriftResult result = analyze(s -> customer(s).setRemarks("changed by hand"));
		final DiagnosticFinding finding = only(result);
		assertEquals("DRIFT010", finding.ruleId());
		assertEquals(DiagnosticSeverity.INFO, finding.effectiveSeverity());
	}

	@Test
	void columnOrderIsInfo() {
		final SchemaDriftResult result = analyze(s -> {
			final Table table = customer(s);
			final Column name = table.getColumns().get("name");
			table.getColumns().remove(name);
			table.getColumns().add(name);
		});
		final DiagnosticFinding finding = only(result);
		assertEquals("DRIFT010", finding.ruleId());
		assertEquals("[id, status, name]", finding.provenance().get("actual.columnOrder"));
	}

	@Test
	void unsupportedObjectTypesAreOutOfScopeNotDropped() {
		final SchemaDriftResult result = analyze(s -> s.getFunctions().add(new Function("calc")));
		assertTrue(result.findings().isEmpty());
		final SchemaDriftItem item = result.items().stream()
				.filter(i -> i.scope() == DiagnosticScope.OUT_OF_SCOPE).findFirst().orElseThrow();
		assertEquals(SchemaDriftItemKind.EXTRA, item.kind());
		assertEquals("FUNCTION", item.target().type());
		assertEquals("calc", item.target().name());
		assertEquals(OutOfScopeReason.UNSUPPORTED_OBJECT_TYPE, item.outOfScopeReason());
		assertEquals(1, result.summary().outOfScopeItems());
	}

	@Test
	void missingSchemaOfACatalog() {
		final Catalog actual = catalog(s -> {
		});
		actual.getSchemas().remove(actual.getSchemas().get("public"));
		final SchemaDriftResult result = SchemaDriftAnalyzer.analyze(catalog(s -> {
		}), actual);
		final DiagnosticFinding finding = only(result);
		assertEquals("DRIFT001", finding.ruleId());
		assertEquals(new DiagnosticTarget("app", "public", "SCHEMA", null, null), finding.target());
	}

	@Test
	void suppressionKeepsTheFindingAndUnusedSuppressionWarns() {
		final DiagnosticTarget target = new DiagnosticTarget("app", "public", "COLUMN", "customer", "note");
		final DiagnosticPolicy policy = new DiagnosticPolicy(SeverityThreshold.WARNING, false, java.util.Map.of(),
				List.of(new DiagnosticSuppression("note", "DRIFT002", target, "Added by the reporting team")));
		final SchemaDriftResult result = SchemaDriftAnalyzer.analyze(catalog(s -> {
		}), catalog(s -> customer(s).getColumns().add(new Column("note").setDataType(DataType.INT))),
				SchemaDriftOptions.defaults().withPolicy(policy));
		assertTrue(only(result).isSuppressed());
		assertTrue(result.policyPassed());
		assertEquals(1, result.summary().suppressedFindings());

		final SchemaDriftResult unused = SchemaDriftAnalyzer.analyze(catalog(s -> {
		}), catalog(s -> {
		}), SchemaDriftOptions.defaults().withPolicy(policy));
		assertEquals(ConfigurationDiagnostic.UNUSED_SUPPRESSION, unused.configurationDiagnostics().getFirst().code());
		assertFalse(unused.policyPassed());
	}

	@Test
	void severityOverrideAndUnknownRule() {
		final DiagnosticPolicy policy = new DiagnosticPolicy(SeverityThreshold.ERROR, false,
				java.util.Map.of("DRIFT002", DiagnosticSeverity.ERROR), List.of());
		final SchemaDriftResult result = SchemaDriftAnalyzer.analyze(catalog(s -> {
		}), catalog(s -> customer(s).getColumns().add(new Column("note").setDataType(DataType.INT))),
				SchemaDriftOptions.defaults().withPolicy(policy));
		assertEquals(DiagnosticSeverity.WARNING, only(result).defaultSeverity());
		assertEquals(DiagnosticSeverity.ERROR, only(result).effectiveSeverity());
		assertFalse(result.policyPassed());
		assertThrows(DiagnosticConfigurationException.class,
				() -> SchemaDriftAnalyzer.analyze(catalog(s -> {
				}), catalog(s -> {
				}), SchemaDriftOptions.defaults().withPolicy(new DiagnosticPolicy(SeverityThreshold.ERROR, false,
						java.util.Map.of("DDL001", DiagnosticSeverity.ERROR), List.of()))));
	}

	@Test
	void databaseConditions() {
		final Catalog actual = catalog(s -> {
		});
		actual.setProductName("MySQL");
		final DiagnosticConfigurationException e = assertThrows(DiagnosticConfigurationException.class,
				() -> SchemaDriftAnalyzer.analyze(catalog(s -> {
				}), actual));
		assertTrue(e.getMessage().contains("different database products"), e.getMessage());

		final Catalog bare = catalog(s -> {
		});
		bare.setProductName(null);
		bare.setProductMajorVersion(null);
		assertThrows(DiagnosticConfigurationException.class, () -> SchemaDriftAnalyzer.analyze(bare, catalog(s -> {
		})));
		final SchemaDriftResult configured = SchemaDriftAnalyzer.analyze(bare, catalog(s -> {
		}), SchemaDriftOptions.defaults().withDatabase("PostgreSQL", "16"));
		assertEquals("PostgreSQL", configured.database().product());
		assertEquals("16", configured.database().actualVersion());
	}

	@Test
	void tableInputsAndKindMismatch() {
		final Table expected = customer(catalog(s -> {
		}).getSchemas().get("public"));
		final Table actual = customer(catalog(s -> customer(s).getColumns().get("name").setNotNull(true))
				.getSchemas().get("public"));
		final SchemaDriftResult result = SchemaDriftAnalyzer.analyze(expected, actual);
		assertEquals("DRIFT003", only(result).ruleId());
		assertThrows(DdlRiskInputException.class,
				() -> SchemaDriftAnalyzer.analyze(expected, expected.getSchema()));
	}

	@Test
	void summaryIsRecomputable() {
		final SchemaDriftResult result = analyze(s -> {
			s.getTables().remove(s.getTables().get("orders"));
			customer(s).getColumns().get("name").setLength(50);
			s.getFunctions().add(new Function("calc"));
		});
		assertEquals(result.summary(), SchemaDriftSummary.of(result.items(), result.evaluations(), result.findings(),
				result.configurationDiagnostics()));
		assertEquals(result.findings().size(),
				result.evaluations().stream().filter(e -> e.outcome() == RuleOutcome.RISK_DETECTED).count());
	}
}
