package com.sqlapp.data.db.partition;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * Writes a {@link PartitionMaintenanceResult} for machines (JSON) and for
 * people (text).
 */
public final class PartitionPlanReport {

	/** Version of the JSON format. */
	public static final int FORMAT_VERSION = 1;

	private static final JsonMapper MAPPER = JsonMapper.builder().enable(SerializationFeature.INDENT_OUTPUT).build();

	private PartitionPlanReport() {
	}

	/**
	 * @param result result
	 * @return the result as JSON
	 */
	public static String toJson(PartitionMaintenanceResult result) {
		return MAPPER.writeValueAsString(toMap(result));
	}

	/**
	 * @param result  result
	 * @param targets database and tables the plan was made for, so that the plan
	 *                can be approved and checked by an apply
	 * @return the result as JSON
	 */
	public static String toJson(PartitionMaintenanceResult result, PartitionPlanTargets targets) {
		return MAPPER.writeValueAsString(toMap(result, targets));
	}

	/**
	 * @param result result
	 * @return the result as maps, lists and strings, in a stable order
	 */
	public static Map<String, Object> toMap(PartitionMaintenanceResult result) {
		return toMap(result, PartitionPlanTargets.UNKNOWN);
	}

	/**
	 * @param result  result
	 * @param targets database and tables the plan was made for
	 * @return the result as maps, lists and strings, in a stable order
	 */
	public static Map<String, Object> toMap(PartitionMaintenanceResult result, PartitionPlanTargets targets) {
		Map<String, Object> map = new LinkedHashMap<>();
		map.put("formatVersion", FORMAT_VERSION);
		map.put("baseTime", result.baseTime().toString());
		Map<String, Object> environment = new LinkedHashMap<>();
		environment.put("productName", result.environment().productName());
		environment.put("productVersion", result.environment().productVersion());
		environment.put("identifierLimit", result.environment().identifierLimit() == null ? null
				: result.environment().identifierLimit().describe());
		map.put("environment", environment);
		DatabaseIdentity identity = targets.identity();
		Map<String, Object> database = new LinkedHashMap<>();
		database.put("systemIdentifier", identity.systemIdentifier());
		database.put("databaseId", identity.databaseId());
		database.put("databaseName", identity.databaseName());
		map.put("database", database);
		Map<String, Object> summary = new LinkedHashMap<>();
		result.summary().forEach((k, v) -> summary.put(k.name(), v));
		map.put("summary", summary);
		List<Object> policies = new ArrayList<>();
		for (PartitionPolicyResult policyResult : result.results()) {
			policies.add(toMap(policyResult, targets.parents().get(policyResult.policy().id()),
					targets.retirements().get(policyResult.policy().id())));
		}
		map.put("policies", policies);
		return map;
	}

	private static Map<String, Object> toMap(PartitionPolicyResult result, ParentTableIdentity parent,
			PartitionRetirement.Plan retirement) {
		PartitionPolicy policy = result.policy();
		PartitionPlan plan = result.plan();
		Map<String, Object> map = new LinkedHashMap<>();
		map.put("id", policy.id());
		map.put("status", result.status().name());
		map.put("policyFingerprint", result.policyFingerprint());
		map.put("stateFingerprint", result.stateFingerprint());
		map.put("planId", result.planId());
		Map<String, Object> resolved = new LinkedHashMap<>();
		resolved.put("table", PartitionMaintenance.qualified(policy.schemaName(), policy.tableName()));
		resolved.put("interval", policy.interval().unit().name());
		if (policy.interval().unit() == PartitionInterval.Unit.YEAR) {
			resolved.put("yearStartMonth", policy.interval().yearStartMonth());
		}
		resolved.put("timeZone", policy.timeZone().getId());
		resolved.put("ahead", policy.ahead());
		resolved.put("retention", policy.retentionText());
		resolved.put("nameTemplate", policy.nameTemplate());
		if (policy.maxPartitions() != null) {
			resolved.put("maxPartitions", policy.maxPartitions());
		}
		if (policy.expiry() != null) {
			Map<String, Object> expiry = new LinkedHashMap<>();
			expiry.put("action", policy.expiry().action().name());
			expiry.put("mode", policy.expiry().mode().name());
			expiry.put("maxPerRun", policy.expiry().maxPerRun());
			expiry.put("finalizePending", policy.expiry().finalizePending());
			if (policy.expiry().archive() != null) {
				Map<String, Object> archive = new LinkedHashMap<>();
				archive.put("schema", policy.expiry().archive().schemaName());
				archive.put("maxPerRun", policy.expiry().archive().maxPerRun());
				expiry.put("archive", archive);
			}
			if (policy.expiry().drop() != null) {
				Map<String, Object> drop = new LinkedHashMap<>();
				drop.put("after", policy.expiry().drop().after().toString());
				drop.put("maxPerRun", policy.expiry().drop().maxPerRun());
				expiry.put("drop", drop);
			}
			resolved.put("expiry", expiry);
		} else {
			resolved.put("expiry", null);
		}
		map.put("policy", resolved);
		Map<String, Object> target = new LinkedHashMap<>();
		target.put("table", result.tableName() == null ? null
				: PartitionMaintenance.qualified(result.schemaName(), result.tableName()));
		target.put("keyColumn", plan == null ? null : plan.keyColumn());
		target.put("keyType", plan == null || plan.keyClass() == null ? null : plan.keyClass().getSimpleName());
		PartitionKey key = plan == null ? null : plan.key();
		if (key != null) {
			Map<String, Object> keyMap = new LinkedHashMap<>();
			keyMap.put("kind", key.kind().name());
			keyMap.put("key", key.describe());
			keyMap.put("column", key.columnName());
			keyMap.put("columnType", key.columnType());
			keyMap.put("valueType", key.valueClass().getSimpleName());
			if (key.isExpression()) {
				keyMap.put("function", key.function());
				keyMap.put("unit", key.unit().toString());
				keyMap.put("timeZone", key.timeZone() == null ? null : key.timeZone().getId());
				keyMap.put("operatorClass", key.operatorClass());
				keyMap.put("boundsFromDatabase", key.databaseBounds());
			}
			target.put("key", keyMap);
		}
		target.put("currentPeriodStart", plan == null ? null : plan.currentPeriodStart().toString());
		target.put("stopped", plan == null || plan.stopped());
		if (parent != null) {
			Map<String, Object> parentMap = new LinkedHashMap<>();
			parentMap.put("id", parent.id());
			parentMap.put("schemaName", parent.schemaName());
			parentMap.put("tableName", parent.tableName());
			target.put("parent", parentMap);
		}
		map.put("target", target);
		List<Object> operations = new ArrayList<>();
		if (plan != null) {
			int order = 1;
			for (PlannedPartition finalize : plan.finalizes()) {
				operations.add(operation("FINALIZE_PARTITION", order++, finalize));
			}
			order = 1;
			for (PlannedPartition create : plan.creates()) {
				operations.add(operation(PartitionApprovedPlan.Operation.ofCreate(create).name(), order++, create));
			}
			order = 1;
			for (PlannedPartition detach : plan.detaches()) {
				operations.add(operation("DETACH_PARTITION", order++, detach));
			}
		}
		if (retirement != null) {
			for (PartitionRetirement.Operation operation : retirement.operations()) {
				operations.add(retirementOperation(operation));
			}
		}
		map.put("operations", operations);
		Map<String, Object> retention = new LinkedHashMap<>();
		retention.put("boundary",
				plan == null || plan.retentionBoundary() == null ? null : plan.retentionBoundary().toString());
		retention.put("expired", plan == null ? List.of() : plan.expired().stream().map(e -> {
			Map<String, Object> m = new LinkedHashMap<>();
			m.put("partition", PartitionMaintenance.qualified(e.schemaName(), e.name()));
			m.put("bound", e.bound().expression());
			return m;
		}).toList());
		retention.put("deferredByLimit", plan == null ? 0 : plan.expiryDeferred());
		map.put("retention", retention);
		if (retirement != null) {
			Map<String, Object> retire = new LinkedHashMap<>();
			retire.put("archiveDeferredByLimit", retirement.archiveDeferred());
			retire.put("dropDeferredByLimit", retirement.dropDeferred());
			retire.put("archiveStopped", retirement.archiveStopped());
			retire.put("dropStopped", retirement.dropStopped());
			map.put("retirement", retire);
		}
		List<PartitionPlanIssue> issues = new ArrayList<>(result.issues());
		if (retirement != null) {
			issues.addAll(retirement.issues());
		}
		map.put("issues", issues.stream().map(i -> {
			Map<String, Object> m = new LinkedHashMap<>();
			m.put("severity", i.severity().name());
			m.put("code", i.code().name());
			m.put("partition", i.partitionName());
			m.put("periodStart", i.periodStart() == null ? null : i.periodStart().toString());
			m.put("message", i.message());
			return m;
		}).toList());
		return map;
	}

	private static Map<String, Object> retirementOperation(PartitionRetirement.Operation operation) {
		Map<String, Object> map = new LinkedHashMap<>();
		map.put("order", operation.order());
		map.put("operation", operation.action() == PartitionExpiry.Action.ARCHIVE ? "ARCHIVE_TABLE" : "DROP_TABLE");
		map.put("partition", operation.qualifiedName());
		map.put("schemaName", operation.schemaName());
		map.put("name", operation.name());
		map.put("tableId", operation.tableId());
		map.put("archiveSchemaName", operation.archiveSchemaName());
		map.put("originalSchemaName", operation.originalSchemaName());
		map.put("lowerTyped", operation.lower());
		map.put("upperTyped", operation.upper());
		map.put("detachedAt", operation.detachedAt() == null ? null : operation.detachedAt().toString());
		map.put("detachRecord", operation.source());
		map.put("sql", operation.sql().stream().map(s -> s.getSqlText()).toList());
		map.put("transactional", true);
		map.put("preconditions", List.of());
		map.put("ready", !operation.sql().isEmpty());
		return map;
	}

	private static Map<String, Object> operation(String kind, int order, PlannedPartition partition) {
		Map<String, Object> operation = new LinkedHashMap<>();
		operation.put("order", order);
		operation.put("operation", kind);
		operation.put("partition", PartitionMaintenance.qualified(partition.schemaName(), partition.name()));
		operation.put("schemaName", partition.schemaName());
		operation.put("name", partition.name());
		operation.put("periodStart", partition.periodStart() == null ? null : partition.periodStart().toString());
		operation.put("lower", partition.bound().lower().toString());
		operation.put("upper", partition.bound().upper().toString());
		operation.put("lowerTyped", PartitionApprovedPlan.canonical(partition.bound().lower()));
		operation.put("upperTyped", PartitionApprovedPlan.canonical(partition.bound().upper()));
		operation.put("sql", partition.sql().stream().map(s -> s.getSqlText()).toList());
		operation.put("transactional", partition.transactional());
		operation.put("preconditions", partition.preconditions().stream().map(p -> {
			Map<String, Object> m = new LinkedHashMap<>();
			m.put("description", p.description());
			m.put("status", p.status().name());
			return m;
		}).toList());
		operation.put("ready", partition.isReady());
		DefaultRowMove move = partition.defaultRowMove();
		if (move != null) {
			Map<String, Object> m = new LinkedHashMap<>();
			m.put("defaultPartition", move.qualifiedName());
			m.put("defaultPartitionId", move.id());
			m.put("rows", move.rows());
			m.put("maxRows", move.maxRows());
			m.put("columns", move.columns());
			operation.put("defaultRowMove", m);
		}
		return operation;
	}

	/**
	 * @param result result
	 * @return a summary for people
	 */
	public static String toText(PartitionMaintenanceResult result) {
		return toText(result, PartitionPlanTargets.UNKNOWN);
	}

	/**
	 * @param result  result
	 * @param targets database and tables the plan was made for, with the archive
	 *                and drop of detached tables
	 * @return a summary for people
	 */
	public static String toText(PartitionMaintenanceResult result, PartitionPlanTargets targets) {
		StringBuilder builder = new StringBuilder();
		builder.append("Partition maintenance plan at ").append(result.baseTime());
		if (result.environment().productName() != null) {
			builder.append(" for ").append(result.environment().productName());
			if (result.environment().productVersion() != null) {
				builder.append(' ').append(result.environment().productVersion());
			}
		}
		builder.append('\n');
		Map<PartitionPolicyResult.Status, Integer> summary = result.summary();
		builder.append("No change: ").append(summary.get(PartitionPolicyResult.Status.NO_CHANGE)).append(", changes: ")
				.append(summary.get(PartitionPolicyResult.Status.CHANGES)).append(", unsupported: ")
				.append(summary.get(PartitionPolicyResult.Status.UNSUPPORTED)).append(", validation failed: ")
				.append(summary.get(PartitionPolicyResult.Status.VALIDATION_FAILED)).append('\n');
		for (PartitionPolicyResult policyResult : result.results()) {
			PartitionPlan plan = policyResult.plan();
			builder.append('\n').append('[').append(policyResult.status()).append("] ")
					.append(policyResult.policy().id());
			if (policyResult.tableName() != null) {
				builder.append(" (")
						.append(PartitionMaintenance.qualified(policyResult.schemaName(), policyResult.tableName()))
						.append(')');
			}
			builder.append('\n');
			if (plan != null) {
				if (plan.stopped()) {
					builder.append("  Stopped: nothing is planned for this table.\n");
				}
				for (PlannedPartition create : plan.creates()) {
					builder.append("  create ").append(create.name()).append(" ").append(create.bound().lower())
							.append(" .. ").append(create.bound().upper());
					if (create.defaultRowMove() != null) {
						builder.append(", moving ").append(create.defaultRowMove().rows()).append(" rows from ")
								.append(create.defaultRowMove().qualifiedName());
					}
					if (!create.isReady()) {
						builder.append(" (not ready)");
					}
					builder.append('\n');
					for (PartitionPrecondition precondition : create.preconditions()) {
						builder.append("    ").append(precondition.status()).append(": ")
								.append(precondition.description()).append('\n');
					}
				}
				if (plan.retentionBoundary() != null) {
					builder.append("  retention boundary ").append(plan.retentionBoundary()).append('\n');
				}
				for (PlannedPartition expired : plan.expired()) {
					builder.append("  expired ").append(expired.name()).append(' ').append(expired.bound().expression())
							.append('\n');
				}
				for (PlannedPartition finalize : plan.finalizes()) {
					builder.append("  finalize ").append(finalize.name())
							.append(" (checked against the run records when applied)\n");
				}
				for (PlannedPartition detach : plan.detaches()) {
					builder.append("  detach ").append(detach.name());
					if (!detach.isReady()) {
						builder.append(" (not ready)");
					}
					builder.append('\n');
				}
				if (plan.expiryDeferred() > 0) {
					builder.append("  expired partitions left for later runs: ").append(plan.expiryDeferred())
							.append('\n');
				}
			}
			PartitionRetirement.Plan retirement = targets.retirements().get(policyResult.policy().id());
			List<PartitionPlanIssue> issues = new ArrayList<>(policyResult.issues());
			if (retirement != null) {
				for (PartitionRetirement.Operation operation : retirement.operations()) {
					builder.append("  ").append(operation.action() == PartitionExpiry.Action.ARCHIVE ? "archive " : "drop ")
							.append(operation.qualifiedName());
					if (operation.archiveSchemaName() != null) {
						builder.append(" to ").append(operation.archiveSchemaName());
					}
					builder.append(" (detached ").append(operation.detachedAt() == null ? "at an unknown time" : operation.detachedAt())
							.append(")\n");
				}
				if (retirement.archiveDeferred() > 0) {
					builder.append("  detached tables left for later archives: ").append(retirement.archiveDeferred())
							.append('\n');
				}
				if (retirement.dropDeferred() > 0) {
					builder.append("  detached tables left for later drops: ").append(retirement.dropDeferred())
							.append('\n');
				}
				issues.addAll(retirement.issues());
			}
			for (PartitionPlanIssue issue : issues) {
				builder.append("  ").append(issue.severity()).append(' ').append(issue.code()).append(": ")
						.append(issue.message()).append('\n');
			}
		}
		return builder.toString();
	}
}
