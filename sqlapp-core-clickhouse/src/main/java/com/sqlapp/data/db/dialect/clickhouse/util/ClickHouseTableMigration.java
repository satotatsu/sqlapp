/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.clickhouse.util;

import java.util.*;
import com.sqlapp.data.db.dialect.*;
import com.sqlapp.data.db.dialect.TableMigration.*;
import com.sqlapp.data.schemas.*;

/** Target-only conversion: logical guarantees are reported, never emulated. */
public final class ClickHouseTableMigration {
	private ClickHouseTableMigration() { }
	public static Result convert(Table source, Table remapped, Dialect from, Dialect target, Map<String,String> options) {
		if (from != null && "ClickHouse".equals(from.getProductName())) {
			if (!options.isEmpty()) throw new IllegalArgumentException("ClickHouse-to-ClickHouse keeps native DDL; targetConversion is not applicable");
			return new Result(remapped.clone(), List.of());
		}
		for (String key : options.keySet())
			if (!Set.of("orderBy", "partitionBy", "indexMode", "indexType", "granularity").contains(key))
				throw new IllegalArgumentException("Unknown ClickHouse conversion setting: " + key);
		Table candidate = remapped.clone();
		candidate.getDefinition().clear();
		candidate.setDialect(target);
		candidate.getSpecifics().keySet().removeIf(key -> key.startsWith("clickhouse."));
		candidate.getSpecifics().put("clickhouse.engine", "MergeTree");
		candidate.getSpecifics().put("clickhouse.order_by", "tuple()");
		List<Diagnostic> findings = new ArrayList<>();
		var pk = candidate.getPrimaryKeyConstraint();
		if (pk != null) {
			List<String> columns = pk.getColumns().stream().map(c -> c.getName()).toList();
			boolean nullable = columns.isEmpty() || columns.stream().anyMatch(name -> candidate.getColumns().get(name) == null
					|| !candidate.getColumns().get(name).isNotNull());
			if (nullable && !options.containsKey("orderBy")) add(findings, source, candidate, "CHMIG003", Category.DECISION_REQUIRED, pk.getName(), columns,
					"ORDER BY tuple()", "The logical primary key has nullable or unavailable columns", "Specify non-null sorting columns explicitly", Check.VERIFIED);
			else if (!nullable && !options.containsKey("orderBy")) {
				candidate.getSpecifics().put("clickhouse.order_by", "(" + String.join(", ", columns.stream().map(target::quote).toList()) + ")");
				add(findings, source, candidate, "CHMIG001", Category.CONVERSION, pk.getName(), columns,
						"ORDER BY", "Primary-key column order retained as sorting order", "Review physical layout", Check.VERIFIED);
			}
			add(findings, source, candidate, "CHMIG002", Category.LOST_GUARANTEE, pk.getName(), columns,
					"Primary key omitted", "MergeTree sorting does not enforce uniqueness", "Validate uniqueness outside ClickHouse", Check.VERIFIED);
		}
		for (var constraint : List.copyOf(candidate.getConstraints())) {
			if (constraint instanceof CheckConstraint) continue;
			if (constraint != pk) {
				String rule = constraint instanceof UniqueConstraint ? "CHMIG004" : constraint instanceof ForeignKeyConstraint ? "CHMIG005" : "CHMIG006";
				List<String> columns = constraint instanceof UniqueConstraint unique ? unique.getColumns().stream().map(c->c.getName()).toList()
						: constraint instanceof AbstractColumnConstraint<?> columnConstraint ? columnConstraint.getColumns().stream().map(c->c.getName()).toList() : List.of();
				String reason = constraint instanceof UniqueConstraint ? "Uniqueness is not enforced"
						: constraint instanceof ForeignKeyConstraint ? "Referential integrity is not enforced" : "ClickHouse does not enforce this constraint";
				add(findings, source, candidate, rule, Category.LOST_GUARANTEE, constraint.getName(), columns,
						"Constraint omitted", reason, "Retain the check in application or validation SQL", Check.VERIFIED);
			}
			candidate.getConstraints().remove(constraint);
		}
		String mode = options.getOrDefault("indexMode", "OMIT");
		if (!Set.of("OMIT", "SKIP_INDEX").contains(mode)) throw new IllegalArgumentException("index mode must be OMIT or SKIP_INDEX");
		String type = options.get("indexType");
		if (mode.equals("SKIP_INDEX")) {
			if (type == null || type.isBlank()) throw new IllegalArgumentException("SKIP_INDEX requires type");
			ClickHouseTypes.validate(type);
		}
		String granularity = options.getOrDefault("granularity", "1");
		if (!granularity.matches("[1-9][0-9]*")) throw new IllegalArgumentException("granularity must be positive");
		for (var index : List.copyOf(candidate.getIndexes())) {
			List<String> names = index.getColumns().stream().map(c -> c.getName()).toList();
			boolean supported = !index.isUnique() && index.getWhere() == null && index.getIncludes().isEmpty()
					&& index.getStatement().isEmpty() && !names.isEmpty()
					&& names.stream().allMatch(name -> name != null && candidate.getColumns().get(name) != null);
			boolean convert = mode.equals("SKIP_INDEX") && supported;
			if (convert) {
				index.getSpecifics().put("clickhouse.type", type);
				index.getSpecifics().put("clickhouse.granularity", granularity);
				index.setIndexType((IndexType)null);
			} else candidate.getIndexes().remove(index);
			add(findings, source, candidate, index.isUnique() ? "CHMIG004" : convert ? "CHMIG008" : "CHMIG007",
					index.isUnique() ? Category.LOST_GUARANTEE : Category.CONVERSION, index.getName(), names,
					convert ? "Skip index " + type : "Index omitted", "Relational indexes have different semantics", "Review query performance", Check.VERIFIED);
		}
		if (candidate.getPartitioning() != null || candidate.getPartitionParent() != null) {
			candidate.setPartitioning(null); candidate.setPartitionParent(null);
			add(findings, source, candidate, "CHMIG009", Category.DECISION_REQUIRED, "partitioning", List.of(),
					"Source partitioning omitted", "Source boundaries are not inferred", "Specify partitionBy if required", Check.VERIFIED);
		}
		for (var column : candidate.getColumns()) {
			SchemaProperties.DATA_TYPE_NAME.setValue(column, null);
			column.setDialect(target);
			if (column.isIdentity() || column.getDataType().isAutoIncrementable()) {
				column.setIdentity(false);
				if (column.getDataType().isAutoIncrementable()) column.setDataType(column.getDataType().getSurrogate());
				add(findings, source, candidate, "CHMIG011", Category.LOST_GUARANTEE, column.getName(), List.of(column.getName()),
						"Identity removed; existing values copied", "Later inserts are not automatically numbered; no target counter exists to synchronize", "Supply keys explicitly", Check.VERIFIED);
			}
		}
		if (options.containsKey("orderBy")) {
			String expression = orderBy(options.get("orderBy"), candidate, target);
			candidate.getSpecifics().put("clickhouse.order_by", expression);
			add(findings, source, candidate, "CHMIG010", Category.CONVERSION, "orderBy", List.of(), expression,
					"Explicit sorting columns", "Review physical layout", Check.VERIFIED);
		}
		if (options.containsKey("partitionBy")) {
			String expression = options.get("partitionBy");
			if (expression.isBlank() || expression.contains(";") || target.createSqlSplitter().parse(expression).size() != 1)
				throw new IllegalArgumentException("partitionBy must be one nonblank expression without a terminator");
			candidate.getSpecifics().put("clickhouse.partition_by", expression);
			add(findings, source, candidate, "CHMIG010", Category.CONVERSION, "partitionBy", List.of(), expression,
					"Expression references cannot be verified statically", "CREATE execution must validate the expression", Check.INDETERMINATE);
		}
		return new Result(candidate, findings);
	}
	private static String orderBy(String text, Table table, Dialect dialect) {
		text = text.strip();
		if (text.startsWith("(") && text.endsWith(")")) text = text.substring(1,text.length()-1);
		List<String> names = new ArrayList<>();
		java.util.regex.Matcher matcher = java.util.regex.Pattern.compile("\\s*(`(?:``|[^`])+`|\"(?:\"\"|[^\"])+\"|[\\p{L}_][\\p{L}\\p{N}_$]*)\\s*(,|$)").matcher(text);
		int at = 0;
		while (at < text.length() && matcher.find(at) && matcher.start() == at) {
			String name = matcher.group(1);
			if (name.startsWith("`") || name.startsWith("\"")) { String q=name.substring(0,1); name=name.substring(1,name.length()-1).replace(q+q,q); }
			if (table.getColumns().get(name) == null) throw new IllegalArgumentException("Unknown orderBy column: " + name);
			names.add(dialect.quote(table.getColumns().get(name).getName())); at=matcher.end();
			if (matcher.group(2).equals(",") && at == text.length()) throw new IllegalArgumentException("orderBy has a trailing comma");
		}
		if (at != text.length() || names.isEmpty()) throw new IllegalArgumentException("orderBy accepts only column names");
		return "(" + String.join(", ",names) + ")";
	}
	private static void add(List<Diagnostic> findings, Table source, Table target, String rule, Category category,
			String definition, List<String> columns, String treatment, String reason, String action, Check check) {
		String id = Identity.of(source) + "/" + Objects.toString(definition, columns.toString());
		findings.add(new Diagnostic(rule,category,id,Identity.of(source),Identity.of(target),definition,columns,treatment,reason,action,check));
	}
}
