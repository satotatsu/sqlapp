package com.sqlapp.data.db.command.partition;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

import com.sqlapp.data.db.partition.DatabaseIdentity;
import com.sqlapp.data.db.partition.ParentTableIdentity;
import com.sqlapp.data.db.partition.PartitionApprovedPlan;
import com.sqlapp.data.db.partition.PartitionApprovedPlan.ApprovedOperation;
import com.sqlapp.data.db.partition.PartitionApprovedPlan.ApprovedParent;
import com.sqlapp.data.db.partition.PartitionPlanReport;
import com.sqlapp.data.db.partition.PartitionPrecondition;
import com.sqlapp.exceptions.CommandException;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads a plan written by {@link PlanPartitionMaintenanceCommand} as an
 * approved plan. The plan is not the input of the SQL: the apply plans again
 * and checks the new plan against it.
 */
public final class ApprovedPlanFile {

	private static final JsonMapper MAPPER = JsonMapper.builder().build();

	private ApprovedPlanFile() {
	}

	public static PartitionApprovedPlan read(File file) {
		try {
			return read(Files.readString(file.toPath(), StandardCharsets.UTF_8));
		} catch (IOException e) {
			throw new CommandException("Approved plan cannot be read: " + file + ": " + e.getMessage(), e);
		}
	}

	public static PartitionApprovedPlan read(String json) {
		JsonNode root;
		try {
			root = MAPPER.readTree(json);
		} catch (JacksonException e) {
			throw new CommandException("Approved plan is not valid JSON: " + e.getOriginalMessage(), e);
		}
		if (root == null || !root.isObject()
				|| root.path("formatVersion").asInt(-1) != PartitionPlanReport.FORMAT_VERSION) {
			throw new CommandException(
					"Not a partition maintenance plan of format version " + PartitionPlanReport.FORMAT_VERSION);
		}
		JsonNode database = root.path("database");
		DatabaseIdentity identity = new DatabaseIdentity(text(database, "systemIdentifier"),
				text(database, "databaseId"), text(database, "databaseName"));
		if (!identity.isComplete()) {
			throw new CommandException("The plan does not identify its database, so it cannot be approved; "
					+ "make the plan with a user that can read the database identity");
		}
		List<ApprovedParent> parents = new ArrayList<>();
		for (JsonNode policy : root.path("policies")) {
			String id = required(policy, "id");
			JsonNode parentNode = policy.path("target").path("parent");
			ParentTableIdentity parent = parentNode.isObject()
					? new ParentTableIdentity(parentNode.path("id").asLong(), text(parentNode, "schemaName"),
							required(parentNode, "tableName"))
					: null;
			List<ApprovedOperation> operations = new ArrayList<>();
			for (JsonNode operation : policy.path("operations")) {
				List<PartitionPrecondition.Status> preconditions = new ArrayList<>();
				for (JsonNode precondition : operation.path("preconditions")) {
					preconditions.add(PartitionPrecondition.Status.valueOf(required(precondition, "status")));
				}
				PartitionApprovedPlan.Operation kind;
				try {
					kind = PartitionApprovedPlan.Operation.valueOf(required(operation, "operation"));
				} catch (IllegalArgumentException e) {
					throw new CommandException("The plan has an unknown operation " + text(operation, "operation")
							+ "; it is not an approvable plan");
				}
				Long tableId = null;
				if (kind.isRetirement()) {
					if (!operation.path("tableId").canConvertToLong()) {
						throw new CommandException(
								"The plan has no tableId for " + kind + "; it is not an approvable plan");
					}
					tableId = operation.path("tableId").asLong();
				}
				operations.add(new ApprovedOperation(kind, operation.path("order").asInt(),
						text(operation, "schemaName"), required(operation, "name"), required(operation, "lowerTyped"),
						required(operation, "upperTyped"), preconditions, tableId));
			}
			parents.add(new ApprovedParent(id, text(policy, "policyFingerprint"), text(policy, "stateFingerprint"),
					parent, operations));
		}
		return new PartitionApprovedPlan(identity, parents);
	}

	private static String text(JsonNode node, String key) {
		JsonNode value = node.get(key);
		return value == null || value.isNull() ? null : value.asString();
	}

	private static String required(JsonNode node, String key) {
		String value = text(node, key);
		if (value == null) {
			throw new CommandException("The plan has no " + key + "; it is not an approvable plan");
		}
		return value;
	}
}
