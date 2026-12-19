/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-jdbc.
 *
 * sqlapp-jdbc is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-jdbc is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-jdbc.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package com.sqlapp.jdbc.client;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Programmatic persistence mapping of a Java type to a registered Schema table.
 * <p>
 * Annotations ({@link DbTable}, {@link DbColumn}, {@link DbId},
 * {@link DbGenerated}, {@link DbTransient}) and this builder compile to the
 * same binding and validation. Settings made here override the annotations of
 * the type. The Schema table, its columns and primary key stay authoritative.
 * </p>
 *
 * <pre>{@code
 * EntityMapping.of(Employee.class).table("employee").schema("hr").column("name", "employee_name")
 * 		.exclude("displayLabel");
 * }</pre>
 *
 * @param <T> the entity type
 */
public final class EntityMapping<T> {

	private final Class<T> type;
	private String table;
	private String schema;
	private String catalog;
	private final Map<String, String> columns = new LinkedHashMap<>();
	private final Set<String> ids = new LinkedHashSet<>();
	private final Set<String> generated = new LinkedHashSet<>();
	private final Set<String> excluded = new LinkedHashSet<>();
	private final Map<String, String> children = new LinkedHashMap<>();
	private final Map<Class<?>, String> childTypes = new LinkedHashMap<>();

	private EntityMapping(final Class<T> type) {
		this.type = Objects.requireNonNull(type, "type");
	}

	/** Starts a mapping of the type, honoring its annotations. */
	public static <T> EntityMapping<T> of(final Class<T> type) {
		return new EntityMapping<>(type);
	}

	/** Table name, overriding {@link DbTable#value()} and the convention. */
	public EntityMapping<T> table(final String table) {
		this.table = requireName(table, "table");
		return this;
	}

	/** Schema name used to resolve the table. */
	public EntityMapping<T> schema(final String schema) {
		this.schema = requireName(schema, "schema");
		return this;
	}

	/** Catalog name used to resolve the table. */
	public EntityMapping<T> catalog(final String catalog) {
		this.catalog = requireName(catalog, "catalog");
		return this;
	}

	/** Maps a property to a column name. */
	public EntityMapping<T> column(final String property, final String column) {
		columns.put(requireName(property, "property"), requireName(column, "column"));
		return this;
	}

	/**
	 * Declares the primary-key properties. They must name exactly the Schema
	 * primary-key columns.
	 */
	public EntityMapping<T> id(final String... properties) {
		ids.addAll(names(properties));
		return this;
	}

	/** Declares properties whose values the database generates. */
	public EntityMapping<T> generated(final String... properties) {
		generated.addAll(names(properties));
		return this;
	}

	/** Excludes properties from the mapping. */
	public EntityMapping<T> exclude(final String... properties) {
		excluded.addAll(names(properties));
		return this;
	}

	/**
	 * Declares a collection property holding child entities, like
	 * {@link DbChildren}; the child table must have exactly one foreign key to this
	 * table.
	 */
	public EntityMapping<T> children(final String property) {
		return children(property, "");
	}

	/** Declares a child collection property using the named foreign key. */
	public EntityMapping<T> children(final String property, final String foreignKey) {
		children.put(requireName(property, "property"), java.util.Objects.requireNonNull(foreignKey, "foreignKey"));
		return this;
	}

	/**
	 * Declares a child entity type without a collection property, for entity
	 * sessions that create children with {@code newEntity(parent, ...)}.
	 */
	public EntityMapping<T> child(final Class<?> childType) {
		return child(childType, "");
	}

	/** Declares a child entity type using the named foreign key. */
	public EntityMapping<T> child(final Class<?> childType, final String foreignKey) {
		childTypes.put(java.util.Objects.requireNonNull(childType, "childType"),
				java.util.Objects.requireNonNull(foreignKey, "foreignKey"));
		return this;
	}

	/** Everything stated by this mapping, for fingerprints. */
	String describe() {
		final Map<String, String> childNames = new LinkedHashMap<>();
		childTypes.forEach((child, foreignKey) -> childNames.put(child.getName(), foreignKey));
		return java.util.Arrays
				.asList(type.getName(), table, schema, catalog, columns, ids, generated, excluded, children, childNames)
				.toString();
	}

	Map<String, String> childrenProperties() {
		return Collections.unmodifiableMap(children);
	}

	Map<Class<?>, String> childTypes() {
		return Collections.unmodifiableMap(childTypes);
	}

	Class<T> type() {
		return type;
	}

	String table() {
		return table;
	}

	String schema() {
		return schema;
	}

	String catalog() {
		return catalog;
	}

	Map<String, String> columns() {
		return Collections.unmodifiableMap(columns);
	}

	Set<String> ids() {
		return Collections.unmodifiableSet(ids);
	}

	Set<String> generated() {
		return Collections.unmodifiableSet(generated);
	}

	Set<String> excluded() {
		return Collections.unmodifiableSet(excluded);
	}

	private static String requireName(final String value, final String what) {
		Objects.requireNonNull(value, what);
		if (value.isBlank()) {
			throw new IllegalArgumentException(what + " must not be blank");
		}
		return value;
	}

	private static List<String> names(final String... properties) {
		Objects.requireNonNull(properties, "properties");
		if (properties.length == 0) {
			throw new IllegalArgumentException("At least one property is required");
		}
		Arrays.stream(properties).forEach(p -> requireName(p, "property"));
		return Arrays.asList(properties);
	}
}
