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

import java.lang.reflect.InvocationTargetException;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.time.temporal.Temporal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import com.sqlapp.data.converter.Converters;

/**
 * Column-to-property assignment for one executed result. Built once per
 * statement from its result metadata, then applied to every row.
 */
final class ResultMappingPlan<T> implements RowMapper<T> {

	private final ResultTypeMetadata metadata;
	private final Converters converters;
	private final String sourceIdentity;
	/** Column index (1-based) per property, in property order. */
	private final List<Assignment> assignments;

	private ResultMappingPlan(final ResultTypeMetadata metadata, final Converters converters,
			final String sourceIdentity, final List<Assignment> assignments) {
		this.metadata = metadata;
		this.converters = converters;
		this.sourceIdentity = sourceIdentity;
		this.assignments = assignments;
	}

	private record Assignment(ResultTypeMetadata.Property property, int columnIndex, String label) {
	}

	static <T> ResultMappingPlan<T> create(final ResultTypeMetadata metadata, final ResultSetMetaData resultMetaData,
			final Map<String, String> explicitColumns, final Set<String> excludedProperties,
			final Converters converters, final String sourceIdentity) throws SQLException {
		final int columnCount = resultMetaData.getColumnCount();
		final List<String> labels = new ArrayList<>(columnCount);
		final Map<String, Integer> seen = new HashMap<>();
		for (int i = 1; i <= columnCount; i++) {
			final String reported = resultMetaData.getColumnLabel(i);
			final String label = reported == null ? "" : reported;
			final Integer previous = seen.put(label.toLowerCase(Locale.ROOT), i);
			if (previous != null) {
				throw new ResultMappingException("Duplicate result column label '" + label + "' (columns " + previous
						+ " and " + i + "); give each column a unique alias", sourceIdentity, null);
			}
			labels.add(label);
		}
		if (metadata.kind() == ResultTypeMetadata.Kind.SCALAR) {
			if (columnCount != 1) {
				throw new ResultMappingException(
						"Scalar result type " + metadata.type().getName()
								+ " requires exactly one column but the query returned " + columnCount,
						sourceIdentity, null);
			}
			if (!explicitColumns.isEmpty() || !excludedProperties.isEmpty()) {
				throw new ResultMappingException(
						"Scalar result type " + metadata.type().getName()
								+ " has no properties; remove the column mappings and excluded properties",
						sourceIdentity, null);
			}
			return new ResultMappingPlan<>(metadata, converters, sourceIdentity, List.of());
		}
		final Map<String, ResultTypeMetadata.Property> properties = metadata.properties();
		for (final String excluded : excludedProperties) {
			if (!properties.containsKey(excluded)) {
				throw new ResultMappingException(
						"Excluded property '" + excluded + "' does not exist on " + metadata.type().getName(),
						sourceIdentity, null);
			}
			if (metadata.kind() == ResultTypeMetadata.Kind.RECORD) {
				throw new ResultMappingException(
						"Record component '" + excluded
								+ "' cannot be excluded; every component is a constructor argument",
						sourceIdentity, null);
			}
		}
		final Map<String, Assignment> assigned = new LinkedHashMap<>();
		// 1. Explicit mappings win.
		for (final Map.Entry<String, String> entry : explicitColumns.entrySet()) {
			final int index = indexOfLabel(labels, entry.getKey());
			if (index < 0) {
				throw new ResultMappingException(
						"Explicitly mapped column '" + entry.getKey() + "' is not in the result; columns are " + labels,
						sourceIdentity, null);
			}
			final ResultTypeMetadata.Property property = properties.get(entry.getValue());
			if (property == null) {
				throw new ResultMappingException("Explicit mapping targets unknown property '" + entry.getValue()
						+ "' of " + metadata.type().getName(), sourceIdentity, null);
			}
			assign(assigned, property, index + 1, labels.get(index), sourceIdentity);
		}
		final Set<String> explicitLabels = lowerCaseKeys(explicitColumns);
		for (int i = 0; i < labels.size(); i++) {
			final String label = labels.get(i);
			if (explicitLabels.contains(label.toLowerCase(Locale.ROOT))) {
				continue;
			}
			final ResultTypeMetadata.Property property = resolve(properties, label, sourceIdentity);
			if (property == null || excludedProperties.contains(property.name())) {
				continue; // extra columns are ignored
			}
			assign(assigned, property, i + 1, label, sourceIdentity);
		}
		final List<String> missing = new ArrayList<>();
		final List<Assignment> ordered = new ArrayList<>();
		for (final ResultTypeMetadata.Property property : properties.values()) {
			final Assignment assignment = assigned.get(property.name());
			if (assignment == null) {
				if (!excludedProperties.contains(property.name())) {
					missing.add(property.name());
				}
			} else {
				ordered.add(assignment);
			}
		}
		if (!missing.isEmpty()) {
			throw new ResultMappingException(
					"No result column for " + metadata.type().getSimpleName() + " properties " + missing
							+ "; result columns are " + labels
							+ ". Add the columns or aliases, map them explicitly, or exclude the properties",
					sourceIdentity, null);
		}
		return new ResultMappingPlan<>(metadata, converters, sourceIdentity, List.copyOf(ordered));
	}

	private static Set<String> lowerCaseKeys(final Map<String, String> map) {
		final java.util.HashSet<String> result = new java.util.HashSet<>();
		for (final String key : map.keySet()) {
			result.add(key.toLowerCase(Locale.ROOT));
		}
		return result;
	}

	private static int indexOfLabel(final List<String> labels, final String label) {
		for (int i = 0; i < labels.size(); i++) {
			if (labels.get(i).equals(label)) {
				return i;
			}
		}
		for (int i = 0; i < labels.size(); i++) {
			if (labels.get(i).equalsIgnoreCase(label)) {
				return i;
			}
		}
		return -1;
	}

	private static void assign(final Map<String, Assignment> assigned, final ResultTypeMetadata.Property property,
			final int columnIndex, final String label, final String sourceIdentity) {
		final Assignment previous = assigned.putIfAbsent(property.name(), new Assignment(property, columnIndex, label));
		if (previous != null) {
			throw new ResultMappingException("Columns '" + previous.label() + "' and '" + label
					+ "' both map to property '" + property.name() + "'; use SQL aliases or an explicit mapping",
					sourceIdentity, null);
		}
	}

	/**
	 * Exact name, then the snake_case-to-camelCase convention, then a unique
	 * case-insensitive match.
	 */
	private static ResultTypeMetadata.Property resolve(final Map<String, ResultTypeMetadata.Property> properties,
			final String label, final String sourceIdentity) {
		ResultTypeMetadata.Property property = properties.get(label);
		if (property != null) {
			return property;
		}
		final String camel = toCamelCase(label);
		property = properties.get(camel);
		if (property != null) {
			return property;
		}
		ResultTypeMetadata.Property found = null;
		for (final ResultTypeMetadata.Property candidate : properties.values()) {
			if (candidate.name().equalsIgnoreCase(label) || candidate.name().equalsIgnoreCase(camel)) {
				if (found != null) {
					throw new ResultMappingException("Column '" + label + "' matches both properties '" + found.name()
							+ "' and '" + candidate.name() + "'; use an explicit mapping", sourceIdentity, null);
				}
				found = candidate;
			}
		}
		return found;
	}

	static String toCamelCase(final String label) {
		final StringBuilder builder = new StringBuilder(label.length());
		boolean upper = false;
		for (int i = 0; i < label.length(); i++) {
			final char c = label.charAt(i);
			if (c == '_') {
				upper = builder.length() > 0;
			} else if (upper) {
				builder.append(Character.toUpperCase(c));
				upper = false;
			} else {
				builder.append(Character.toLowerCase(c));
			}
		}
		return builder.toString();
	}

	@SuppressWarnings("unchecked")
	@Override
	public T mapRow(final ResultSet resultSet, final int rowNumber) throws SQLException {
		if (metadata.kind() == ResultTypeMetadata.Kind.SCALAR) {
			return (T) read(resultSet, 1, metadata.type(), "column 1", null);
		}
		try {
			if (metadata.kind() == ResultTypeMetadata.Kind.RECORD) {
				final Object[] values = new Object[metadata.properties().size()];
				for (final Assignment assignment : assignments) {
					values[assignment.property().componentIndex()] = read(resultSet, assignment.columnIndex(),
							assignment.property().type(), assignment.label(), assignment.property().name());
				}
				return (T) metadata.instantiate(values);
			}
			final Object bean = metadata.instantiate(null);
			for (final Assignment assignment : assignments) {
				final Object value = read(resultSet, assignment.columnIndex(), assignment.property().type(),
						assignment.label(), assignment.property().name());
				assignment.property().set(bean, value);
			}
			return (T) bean;
		} catch (final InvocationTargetException e) {
			throw new ResultMappingException(
					"Cannot create " + metadata.type().getName() + " for row " + rowNumber + ": " + e.getCause(),
					sourceIdentity, e.getCause());
		} catch (final ReflectiveOperationException e) {
			throw new ResultMappingException("Cannot create " + metadata.type().getName() + " for row " + rowNumber,
					sourceIdentity, e);
		}
	}

	private Object read(final ResultSet resultSet, final int columnIndex, final Class<?> target, final String label,
			final String propertyName) throws SQLException {
		Object value = resultSet.getObject(columnIndex);
		if (value == null || resultSet.wasNull()) {
			if (target.isPrimitive()) {
				throw new ResultMappingException(
						"Column '" + label + "' is SQL NULL but "
								+ (propertyName == null ? "the scalar result" : "property '" + propertyName + "'")
								+ " has primitive type " + target.getName() + "; use a wrapper type",
						sourceIdentity, null);
			}
			return null;
		}
		final Class<?> boxed = box(target);
		if (boxed.isInstance(value)) {
			return value;
		}
		if (!(value instanceof CharSequence)
				&& (Temporal.class.isAssignableFrom(boxed) || boxed.getName().startsWith("java.time."))) {
			try {
				final Object typed = resultSet.getObject(columnIndex, boxed);
				if (boxed.isInstance(typed)) {
					return typed;
				}
			} catch (final SQLException | RuntimeException | AbstractMethodError ignore) {
				// Fall back to the shared converter policy.
			}
		}
		try {
			final Object converted = converters.convertObject(value, boxed);
			if (converted == null) {
				throw new ResultMappingException("Cannot convert column '" + label + "' value of type "
						+ value.getClass().getName() + " to " + target.getName(), sourceIdentity, null);
			}
			return converted;
		} catch (final ResultMappingException e) {
			throw e;
		} catch (final RuntimeException e) {
			throw new ResultMappingException("Cannot convert column '" + label + "' value of type "
					+ value.getClass().getName() + " to " + target.getName() + ": " + e.getMessage(), sourceIdentity,
					e);
		}
	}

	private static Class<?> box(final Class<?> type) {
		if (!type.isPrimitive()) {
			return type;
		}
		if (type == int.class) {
			return Integer.class;
		} else if (type == long.class) {
			return Long.class;
		} else if (type == boolean.class) {
			return Boolean.class;
		} else if (type == double.class) {
			return Double.class;
		} else if (type == float.class) {
			return Float.class;
		} else if (type == short.class) {
			return Short.class;
		} else if (type == byte.class) {
			return Byte.class;
		} else if (type == char.class) {
			return Character.class;
		}
		return type;
	}
}
