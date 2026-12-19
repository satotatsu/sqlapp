/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-hirdb.
 *
 * sqlapp-core-hirdb is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-hirdb is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-hirdb.  If not, see <http://www.gnu.org/licenses/>.
 */
package com.sqlapp.data.db.dialect.hirdb;

import java.sql.*;
import java.util.*;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.schemas.*;

/**
 * Read-only provider prerequisite discovery; registration never implies runtime
 * compatibility.
 */
public final class HiRDBEnvironmentAssessment {
	private HiRDBEnvironmentAssessment() {
	}

	/**
	 * One provider registration requirement and observed registration.
	 *
	 * @param typeSchema     canonical type owner
	 * @param typeName       canonical type identifier
	 * @param requiredKind   D for datatype, I for index provider
	 * @param pluginName     registered provider name, null when absent
	 * @param registeredKind observed provider kind, null when absent
	 * @param pluginVersion  observed provider version, null when absent
	 */
	public record Provider(String typeSchema, String typeName, String requiredKind, String pluginName,
			String registeredKind, String pluginVersion) {
		/**
		 * Checks whether the required provider kind is registered.
		 *
		 * @return true only for an existing registration of the required provider kind
		 */
		public boolean registered() {
			return pluginName != null && requiredKind.equals(registeredKind);
		}
	}

	/**
	 * Environment inventory, with runtime/licensing checks explicitly deferred.
	 *
	 * @param productVersion observed JDBC server product version
	 * @param driverVersion  observed JDBC driver version
	 * @param providers      immutable provider registration results
	 * @param manualChecks   prerequisites not provable from these catalog reads
	 */
	public record Result(String productVersion, String driverVersion, List<Provider> providers,
			List<String> manualChecks) {
		/**
		 * Creates immutable result lists.
		 *
		 * @param productVersion observed product version
		 * @param driverVersion  observed driver version
		 * @param providers      registration results
		 * @param manualChecks   unverified environment checks
		 */
		public Result {
			providers = List.copyOf(providers);
			manualChecks = List.copyOf(manualChecks);
		}

		/**
		 * Checks the provider registration set without certifying runtime readiness.
		 *
		 * @return provider-registration result only; not a runtime readiness guarantee
		 */
		public boolean registrationsSatisfied() {
			return providers.stream().allMatch(Provider::registered);
		}
	}

	/**
	 * Inspects one canonical schema without DDL, library loading or system changes.
	 * At most one SQL_PLUGINS query is used for the entire required provider set.
	 *
	 * @param connection explicitly selected HiRDB connection
	 * @param schema     canonical target schema
	 * @return registrations and explicit manual prerequisites
	 * @throws SQLException on metadata or catalog failures
	 */
	public static Result inspect(Connection connection, Schema schema) throws SQLException {
		Objects.requireNonNull(connection);
		Objects.requireNonNull(schema);
		var metadata = connection.getMetaData();
		String product = metadata.getDatabaseProductName();
		int major = metadata.getDatabaseMajorVersion();
		if (product == null || !product.strip().matches("(?i)HiRDB(?:\\b.*)?") || major != 0 && major != 10)
			throw new UnsupportedOperationException("Environment assessment supports HiRDB V10 only");
		var required = new LinkedHashMap<List<String>, String>();
		var manual = new LinkedHashSet<String>();
		if (major == 0)
			manual.add("Confirm the actual server is Version 10; JDBC did not report a major version");
		manual.add(
				"Registered providers still require product-version, platform, bitness, library and execution validation; no runtime binary was loaded");
		var tables = new ArrayList<Table>();
		tables.addAll(schema.getTables());
		tables.addAll(schema.getViews());
		for (var table : tables) {
			for (var column : table.getColumns()) {
				if (column.getDataType() == DataType.SQLXML)
					require(required, "MASTER", "XML", "D");
				else if ("Y".equals(column.getSpecifics().get("hirdb.PLUGIN_TYPE")))
					require(required, column.getSpecifics().get("hirdb.UDT_OWNER"),
							column.getSpecifics().get("hirdb.UDT_NAME"), "D");
				if ("UTF16".equals(column.getCharacterSet()))
					manual.add("Verify UTF16 column " + table.getName() + "." + column.getName()
							+ " on an UTF-8/IVS UTF-8 server with actual driver/byte-boundary tests");
			}
			for (var index : table.getIndexes()) {
				if (index.getIndexType() == IndexType.Xml && !index.getSpecifics().containsKey("hirdb.PARTIAL_PATH"))
					require(required, index.getSpecifics().getOrDefault("hirdb.INDEX_TYPE_OWNER", "MASTER"),
							index.getSpecifics().getOrDefault("hirdb.INDEX_TYPE_NAME", "IXXML"), "I");
				else if (index.getIndexType() == IndexType.Other)
					require(required, index.getSpecifics().get("hirdb.INDEX_TYPE_OWNER"),
							index.getSpecifics().get("hirdb.INDEX_TYPE_NAME"), "I");
			}
			if (table.getPartitioning() != null
					&& (table.getPartitioning().getPartitioningType() == PartitioningType.Range
							|| table.getPartitioning().getSubPartitioningType() == PartitioningType.Range))
				manual.add(
						"RANGE creation does not establish a license for CHANGE RDAREA: verify Advanced High Availability before split/merge; affected rows must be unloaded/reloaded");
		}
		for (var routine : schema.getFunctions())
			routine(manual, routine);
		for (var routine : schema.getProcedures())
			routine(manual, routine);
		for (var type : schema.getTypes()) {
			boolean modeled = false;
			for (var entry : type.getSpecifics().entrySet())
				if (entry.getKey().startsWith("hirdb.EXTERNAL_METHOD.")
						&& entry.getKey().endsWith(".EXTERNAL_LANGUAGE")) {
					modeled = true;
					if (!"SQL".equals(entry.getValue()))
						manual.add("Verify external " + entry.getValue() + " member runtime for " + type.getName()
								+ ": " + type.getSpecifics()
										.get(entry.getKey().replace(".EXTERNAL_LANGUAGE", ".EXTERNAL_NAME")));
				}
			if (!modeled && !type.getDefinition().isEmpty())
				manual.add("Inspect complete member CREATE source and external runtime dependencies for type "
						+ type.getName() + "; member runtime metadata is unavailable");
		}
		var observed = new HashMap<List<String>, Provider>();
		if (!required.isEmpty())
			try (var st = connection.prepareStatement(
					"SELECT TYPE_SCHEMA,TYPE_NAME,PLUGIN_NAME,PLUGIN_TYPE,PLUGIN_VERSION FROM MASTER.SQL_PLUGINS");
					var rs = st.executeQuery()) {
				while (rs.next()) {
					String owner = identifier(rs.getString(1)), name = identifier(rs.getString(2));
					if (owner == null || owner.isBlank() || name == null || name.isBlank())
						throw new SQLException("Missing qualified type identity in HiRDB provider catalog");
					var key = List.of(owner, name);
					String kind = required.get(key);
					if (kind == null)
						continue;
					var found = new Provider(key.get(0), key.get(1), kind, identifier(rs.getString(3)),
							identifier(rs.getString(4)), identifier(rs.getString(5)));
					if (observed.putIfAbsent(key, found) != null)
						throw new SQLException("Ambiguous HiRDB provider registration: " + key);
				}
			}
		var providers = new ArrayList<Provider>();
		required.forEach((key, kind) -> providers
				.add(observed.getOrDefault(key, new Provider(key.get(0), key.get(1), kind, null, null, null))));
		return new Result(metadata.getDatabaseProductVersion(), metadata.getDriverVersion(), providers,
				new ArrayList<>(manual));
	}

	private static String identifier(String value) {
		return value == null ? null : value.stripTrailing();
	}

	private static void require(Map<List<String>, String> required, String owner, String name, String kind) {
		if (owner == null || owner.isBlank() || name == null || name.isBlank())
			throw new IllegalArgumentException("Provider assessment requires canonical qualified type identity");
		var key = List.of(owner, name);
		String old = required.putIfAbsent(key, kind);
		if (old != null && !old.equals(kind))
			throw new IllegalArgumentException("Conflicting datatype/index provider identity: " + key);
	}

	private static void routine(Set<String> manual, Routine<?> routine) {
		String language = routine.getLanguage();
		if (language == null)
			manual.add("Inspect complete CREATE source for routine " + routine.getName()
					+ "; execution-language metadata is unavailable");
		else if (!"SQL".equals(language))
			manual.add("Verify external " + language + " runtime for " + routine.getName() + ", external name="
					+ routine.getSpecifics().get("hirdb.EXTERNAL_NAME") + ", parameter style="
					+ routine.getSpecifics().get("hirdb.PARAMETER_STYLE") + ", JAR="
					+ routine.getSpecifics().get("hirdb.JAR_NAME"));
	}
}
