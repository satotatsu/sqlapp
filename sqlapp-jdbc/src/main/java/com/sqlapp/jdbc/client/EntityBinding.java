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

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.data.schemas.UniqueConstraint;

/**
 * Compiled, immutable persistence binding of one Java type to one Schema table.
 */
final class EntityBinding {

	private final Class<?> type;
	private final Table table;
	private final boolean record;
	private final List<PropertyBinding> properties;
	private final Map<String, PropertyBinding> byProperty;
	private final Map<String, PropertyBinding> byColumn;
	private final List<PropertyBinding> keys;
	private final List<String> unmappedWritableColumns;

	private EntityBinding(final Class<?> type, final Table table, final List<PropertyBinding> properties,
			final List<PropertyBinding> keys, final List<String> unmappedWritableColumns) {
		this.type = type;
		this.table = table;
		this.record = type.isRecord();
		this.properties = List.copyOf(properties);
		final Map<String, PropertyBinding> p = new LinkedHashMap<>();
		final Map<String, PropertyBinding> c = new LinkedHashMap<>();
		for (final PropertyBinding property : properties) {
			p.put(property.name(), property);
			c.put(property.column().getName(), property);
		}
		this.byProperty = Collections.unmodifiableMap(p);
		this.byColumn = Collections.unmodifiableMap(c);
		this.keys = List.copyOf(keys);
		this.unmappedWritableColumns = List.copyOf(unmappedWritableColumns);
	}

	Class<?> type() {
		return type;
	}

	Table table() {
		return table;
	}

	boolean isRecord() {
		return record;
	}

	List<PropertyBinding> properties() {
		return properties;
	}

	PropertyBinding property(final String name) {
		return byProperty.get(name);
	}

	PropertyBinding propertyForColumn(final String columnName) {
		return byColumn.get(columnName);
	}

	/** Primary-key properties in Schema key order; empty without a primary key. */
	List<PropertyBinding> keys() {
		return keys;
	}

	/** Writable table columns that no property maps. */
	List<String> unmappedWritableColumns() {
		return unmappedWritableColumns;
	}

	String tableIdentity() {
		final StringBuilder builder = new StringBuilder();
		if (table.getCatalogName() != null) {
			builder.append(table.getCatalogName()).append('.');
		}
		if (table.getSchemaName() != null) {
			builder.append(table.getSchemaName()).append('.');
		}
		return builder.append(table.getName()).toString();
	}

	/** One mapped property. */
	record PropertyBinding(String name, Class<?> javaType, Column column, Accessor accessor, boolean key,
			boolean generated, boolean writable) {

		Object get(final Object entity) {
			return accessor.get(entity);
		}

		boolean canAssign() {
			return accessor.canSet();
		}

		void set(final Object entity, final Object value) {
			accessor.set(entity, value);
		}
	}

	/** Reads and, for mutable entities, writes a property. */
	static final class Accessor {
		private final Method getter;
		private final Method setter;
		private final Field field;

		private Accessor(final Method getter, final Method setter, final Field field) {
			this.getter = getter;
			this.setter = setter;
			this.field = field;
		}

		Object get(final Object entity) {
			try {
				if (getter != null) {
					return getter.invoke(entity);
				}
				return field.get(entity);
			} catch (final IllegalAccessException e) {
				throw new MappingException("Cannot read property " + name() + ": " + e.getMessage(), e);
			} catch (final InvocationTargetException e) {
				throw new MappingException("Getter of property " + name() + " failed: " + e.getCause(), e.getCause());
			}
		}

		boolean canSet() {
			return setter != null || (field != null && !Modifier.isFinal(field.getModifiers()));
		}

		void set(final Object entity, final Object value) {
			try {
				if (setter != null) {
					setter.invoke(entity, value);
				} else if (canSet()) {
					field.set(entity, value);
				} else {
					throw new MappingException("Property " + name() + " is not writable");
				}
			} catch (final IllegalAccessException e) {
				throw new MappingException("Cannot write property " + name() + ": " + e.getMessage(), e);
			} catch (final InvocationTargetException e) {
				throw new MappingException("Setter of property " + name() + " failed: " + e.getCause(), e.getCause());
			}
		}

		private String name() {
			return field != null ? field.getName() : getter.getName();
		}
	}

	// ---- compilation -----------------------------------------------------------

	private record Candidate(String name, Class<?> type, Accessor accessor, java.lang.reflect.AnnotatedElement element) {
	}

	static EntityBinding compile(final EntityMapping<?> mapping, final List<Table> tables) {
		final Class<?> type = mapping.type();
		final Table table = resolveTable(mapping, tables);
		final List<Candidate> candidates = candidates(type);
		final Set<String> known = candidates.stream().map(Candidate::name).collect(Collectors.toSet());
		for (final Set<String> names : List.of(mapping.columns().keySet(), mapping.ids(), mapping.generated(),
				mapping.excluded())) {
			for (final String name : names) {
				if (!known.contains(name)) {
					throw new MappingException("Unknown property " + name + " in the mapping of " + type.getName());
				}
			}
		}
		final UniqueConstraint primaryKey = table.getPrimaryKeyConstraint();
		final List<String> pkColumns = primaryKey == null ? List.of()
				: primaryKey.getColumns().stream().map(c -> c.getName()).toList();
		final List<PropertyBinding> properties = new ArrayList<>();
		final Set<String> usedColumns = new HashSet<>();
		final Set<String> declaredIds = new HashSet<>();
		for (final Candidate candidate : candidates) {
			if (mapping.excluded().contains(candidate.name())
					|| candidate.element().isAnnotationPresent(DbTransient.class)) {
				continue;
			}
			String columnName = mapping.columns().get(candidate.name());
			if (columnName == null) {
				final DbColumn annotation = candidate.element().getAnnotation(DbColumn.class);
				if (annotation != null) {
					columnName = annotation.value();
				}
			}
			final Column column = columnName != null ? resolveColumn(table, columnName, type, candidate.name())
					: resolveColumnByConvention(table, candidate.name(), type);
			if (!usedColumns.add(column.getName())) {
				throw new MappingException("Column " + column.getName() + " of " + table.getName()
						+ " is mapped by more than one property of " + type.getName());
			}
			final boolean key = pkColumns.contains(column.getName());
			if (mapping.ids().contains(candidate.name()) || candidate.element().isAnnotationPresent(DbId.class)) {
				declaredIds.add(column.getName());
			}
			final boolean generated = column.isIdentity() || mapping.generated().contains(candidate.name())
					|| candidate.element().isAnnotationPresent(DbGenerated.class);
			final boolean writable = column.getFormula() == null;
			properties.add(new PropertyBinding(candidate.name(), candidate.type(), column, candidate.accessor(), key,
					generated, writable));
		}
		if (!declaredIds.isEmpty() && !declaredIds.equals(new HashSet<>(pkColumns))) {
			throw new MappingException("Declared id properties of " + type.getName() + " map columns " + declaredIds
					+ " but the Schema primary key of " + table.getName() + " is " + pkColumns);
		}
		final List<PropertyBinding> keys = new ArrayList<>();
		for (final String pkColumn : pkColumns) {
			properties.stream().filter(p -> p.column().getName().equals(pkColumn)).findFirst().ifPresent(keys::add);
		}
		if (!keys.isEmpty() && keys.size() != pkColumns.size()) {
			throw new MappingException("Mapping of " + type.getName() + " covers only part of the primary key "
					+ pkColumns + " of " + table.getName() + "; map every key column");
		}
		final List<String> unmapped = table.getColumns().stream()
				.filter(c -> c.getFormula() == null && !c.isIdentity() && !usedColumns.contains(c.getName()))
				.map(Column::getName).toList();
		return new EntityBinding(type, table, properties, keys, unmapped);
	}

	private static Table resolveTable(final EntityMapping<?> mapping, final List<Table> tables) {
		final DbTable annotation = mapping.type().getAnnotation(DbTable.class);
		String name = mapping.table();
		String schema = mapping.schema();
		String catalog = mapping.catalog();
		if (annotation != null) {
			if (name == null && !annotation.value().isEmpty()) {
				name = annotation.value();
			}
			if (schema == null && !annotation.schema().isEmpty()) {
				schema = annotation.schema();
			}
			if (catalog == null && !annotation.catalog().isEmpty()) {
				catalog = annotation.catalog();
			}
		}
		final List<String> names = name != null ? List.of(name)
				: List.of(snakeCase(mapping.type().getSimpleName()), mapping.type().getSimpleName());
		for (final String candidate : names) {
			final Table table = findTable(tables, candidate, schema, catalog, mapping.type());
			if (table != null) {
				return table;
			}
		}
		throw new MappingException("No registered Schema table matches " + mapping.type().getName() + " (tried "
				+ names + (schema != null ? " in schema " + schema : "") + "); register the Schema table or set"
				+ " @DbTable / EntityMapping.table(...)");
	}

	private static Table findTable(final List<Table> tables, final String name, final String schema,
			final String catalog, final Class<?> type) {
		List<Table> matches = tables.stream()
				.filter(t -> name.equals(t.getName()) && (schema == null || schema.equals(t.getSchemaName()))
						&& (catalog == null || catalog.equals(t.getCatalogName())))
				.toList();
		if (matches.isEmpty()) {
			matches = tables.stream()
					.filter(t -> name.equalsIgnoreCase(t.getName())
							&& (schema == null || schema.equalsIgnoreCase(t.getSchemaName()))
							&& (catalog == null || catalog.equalsIgnoreCase(t.getCatalogName())))
					.toList();
		}
		if (matches.size() > 1) {
			throw new MappingException("Table name " + name + " for " + type.getName() + " is ambiguous: "
					+ matches.stream().map(t -> t.getSchemaName() + "." + t.getName()).toList()
					+ "; set the schema or catalog");
		}
		return matches.isEmpty() ? null : matches.get(0);
	}

	private static Column resolveColumn(final Table table, final String name, final Class<?> type,
			final String property) {
		final Column column = findColumn(table, name, type, property);
		if (column == null) {
			throw new MappingException("Column " + name + " mapped by " + type.getName() + "." + property
					+ " does not exist in table " + table.getName());
		}
		return column;
	}

	private static Column resolveColumnByConvention(final Table table, final String property, final Class<?> type) {
		for (final String name : List.of(property, snakeCase(property))) {
			final Column column = findColumn(table, name, type, property);
			if (column != null) {
				return column;
			}
		}
		throw new MappingException("Property " + type.getName() + "." + property + " has no column in table "
				+ table.getName() + "; map it with @DbColumn or exclude it with @DbTransient");
	}

	private static Column findColumn(final Table table, final String name, final Class<?> type,
			final String property) {
		final Column exact = table.getColumns().stream().filter(c -> name.equals(c.getName())).findFirst()
				.orElse(null);
		if (exact != null) {
			return exact;
		}
		final List<Column> matches = table.getColumns().stream().filter(c -> name.equalsIgnoreCase(c.getName()))
				.toList();
		if (matches.size() > 1) {
			throw new MappingException("Column name " + name + " for " + type.getName() + "." + property
					+ " is ambiguous in table " + table.getName() + ": "
					+ matches.stream().map(Column::getName).toList());
		}
		return matches.isEmpty() ? null : matches.get(0);
	}

	static String snakeCase(final String name) {
		final StringBuilder builder = new StringBuilder();
		for (int i = 0; i < name.length(); i++) {
			final char c = name.charAt(i);
			if (Character.isUpperCase(c)) {
				if (i > 0 && (Character.isLowerCase(name.charAt(i - 1)) || Character.isDigit(name.charAt(i - 1))
						|| (i + 1 < name.length() && Character.isLowerCase(name.charAt(i + 1))
								&& Character.isUpperCase(name.charAt(i - 1))))) {
					builder.append('_');
				}
				builder.append(Character.toLowerCase(c));
			} else {
				builder.append(c);
			}
		}
		return builder.toString().toLowerCase(Locale.ROOT);
	}

	private static List<Candidate> candidates(final Class<?> type) {
		final List<Candidate> list = new ArrayList<>();
		if (type.isRecord()) {
			for (final RecordComponent component : type.getRecordComponents()) {
				final Method accessor = component.getAccessor();
				accessor.setAccessible(true);
				list.add(new Candidate(component.getName(), component.getType(), new Accessor(accessor, null, null),
						component));
			}
			return list;
		}
		final List<Class<?>> hierarchy = new ArrayList<>();
		for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
			hierarchy.add(0, c);
		}
		final Set<String> seen = new HashSet<>();
		for (final Class<?> c : hierarchy) {
			for (final Field field : c.getDeclaredFields()) {
				final int modifiers = field.getModifiers();
				if (Modifier.isStatic(modifiers) || Modifier.isTransient(modifiers) || field.isSynthetic()) {
					continue;
				}
				if (!seen.add(field.getName())) {
					throw new MappingException("Field " + field.getName() + " of " + type.getName()
							+ " hides a superclass field; rename it or mark one with @DbTransient");
				}
				final Method getter = findMethod(type, accessorName(field, "get"))
						.or(() -> field.getType() == boolean.class ? findMethod(type, accessorName(field, "is"))
								: java.util.Optional.empty())
						.orElse(null);
				final Method setter = findMethod(type, accessorName(field, "set"), field.getType()).orElse(null);
				if (getter == null || setter == null) {
					field.setAccessible(true);
				}
				list.add(new Candidate(field.getName(), field.getType(), new Accessor(getter, setter, field), field));
			}
		}
		return list;
	}

	private static String accessorName(final Field field, final String prefix) {
		final String name = field.getName();
		return prefix + Character.toUpperCase(name.charAt(0)) + name.substring(1);
	}

	private static java.util.Optional<Method> findMethod(final Class<?> type, final String name,
			final Class<?>... parameterTypes) {
		try {
			final Method method = type.getMethod(name, parameterTypes);
			if (Modifier.isStatic(method.getModifiers())) {
				return java.util.Optional.empty();
			}
			method.setAccessible(true);
			return java.util.Optional.of(method);
		} catch (final NoSuchMethodException | RuntimeException e) {
			return java.util.Optional.empty();
		}
	}
}
