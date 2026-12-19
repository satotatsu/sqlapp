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

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.temporal.Temporal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Cached reflection metadata of a result type. Immutable and shareable.
 */
final class ResultTypeMetadata {

	enum Kind {
		SCALAR, RECORD, BEAN
	}

	private final Class<?> type;
	private final Kind kind;
	private final Constructor<?> constructor;
	/** Properties in record component order, or bean declaration order. */
	private final Map<String, Property> properties;

	private ResultTypeMetadata(final Class<?> type, final Kind kind, final Constructor<?> constructor,
			final Map<String, Property> properties) {
		this.type = type;
		this.kind = kind;
		this.constructor = constructor;
		this.properties = properties;
	}

	Class<?> type() {
		return type;
	}

	Kind kind() {
		return kind;
	}

	Map<String, Property> properties() {
		return properties;
	}

	static ResultTypeMetadata of(final Class<?> type) {
		if (isScalar(type)) {
			return new ResultTypeMetadata(type, Kind.SCALAR, null, Map.of());
		}
		if (type.isRecord()) {
			final RecordComponent[] components = type.getRecordComponents();
			final Class<?>[] parameterTypes = new Class<?>[components.length];
			final Map<String, Property> properties = new LinkedHashMap<>();
			for (int i = 0; i < components.length; i++) {
				parameterTypes[i] = components[i].getType();
				properties.put(components[i].getName(), new Property(components[i].getName(), components[i].getType(),
						components[i].getGenericType(), i, null, null));
			}
			try {
				final Constructor<?> constructor = type.getDeclaredConstructor(parameterTypes);
				constructor.setAccessible(true);
				return new ResultTypeMetadata(type, Kind.RECORD, constructor, Collections.unmodifiableMap(properties));
			} catch (final NoSuchMethodException | RuntimeException e) {
				throw new ResultMappingException(
						"Cannot access the canonical constructor of record " + type.getName() + ": " + e.getMessage());
			}
		}
		if (type.isInterface() || Modifier.isAbstract(type.getModifiers()) || type.isArray() || type.isEnum()
				|| type.isPrimitive()) {
			throw new ResultMappingException("Unsupported result type " + type.getName()
					+ ": use a scalar type, a record, a class with a no-argument constructor, or a RowMapper");
		}
		final Constructor<?> constructor;
		try {
			constructor = type.getDeclaredConstructor();
			constructor.setAccessible(true);
		} catch (final NoSuchMethodException | RuntimeException e) {
			throw new ResultMappingException("Result type " + type.getName()
					+ " needs a no-argument constructor or must be a record; use a RowMapper for other construction paths");
		}
		final Map<String, Property> properties = new LinkedHashMap<>();
		for (final boolean bridge : new boolean[] { false, true }) {
			final Set<String> declared = Set.copyOf(properties.keySet());
			for (final Method method : type.getMethods()) {
				if (method.isBridge() != bridge || !isSetter(method)) {
					continue;
				}
				final String name = propertyName(type, method.getName().substring(3));
				if (declared.contains(name)) {
					// The bridge of a setter that overrides a generic one.
					continue;
				}
				if (properties.containsKey(name)) {
					throw new ResultMappingException("Result type " + type.getName() + " has overloaded setters for "
							+ name + "; use an explicit RowMapper");
				}
				try {
					// A public method of a class that is not public needs this.
					method.setAccessible(true);
				} catch (final RuntimeException ignore) {
					// A public method of an exported class works without it.
				}
				properties.put(name, new Property(name, method.getParameterTypes()[0],
						method.getGenericParameterTypes()[0], -1, method, null));
			}
		}
		for (Class<?> current = type; current != null && current != Object.class; current = current.getSuperclass()) {
			for (final Field field : current.getDeclaredFields()) {
				final int modifiers = field.getModifiers();
				if (Modifier.isStatic(modifiers) || Modifier.isFinal(modifiers) || Modifier.isTransient(modifiers)
						|| field.isSynthetic() || properties.containsKey(field.getName())) {
					continue;
				}
				try {
					field.setAccessible(true);
				} catch (final RuntimeException e) {
					continue;
				}
				properties.put(field.getName(),
						new Property(field.getName(), field.getType(), field.getGenericType(), -1, null, field));
			}
		}
		if (properties.isEmpty()) {
			throw new ResultMappingException("Result type " + type.getName() + " has no writable properties");
		}
		return new ResultTypeMetadata(type, Kind.BEAN, constructor, Collections.unmodifiableMap(properties));
	}

	private static boolean isSetter(final Method method) {
		final String name = method.getName();
		return !Modifier.isStatic(method.getModifiers()) && method.getParameterCount() == 1 && name.length() > 3
				&& name.startsWith("set") && !Character.isLowerCase(name.charAt(3));
	}

	/**
	 * Property of a setter: the field of that name, ignoring case as in
	 * {@code setURL} for {@code url}, or the decapitalized name.
	 */
	private static String propertyName(final Class<?> type, final String suffix) {
		final String name = Character.toLowerCase(suffix.charAt(0)) + suffix.substring(1);
		String found = null;
		for (Class<?> current = type; current != null && current != Object.class; current = current.getSuperclass()) {
			for (final Field field : current.getDeclaredFields()) {
				if (Modifier.isStatic(field.getModifiers()) || field.isSynthetic()) {
					continue;
				}
				if (field.getName().equals(name)) {
					return name;
				}
				if (found == null && field.getName().equalsIgnoreCase(name)) {
					found = field.getName();
				}
			}
		}
		return found == null ? name : found;
	}

	static boolean isScalar(final Class<?> type) {
		return type.isPrimitive() && type != void.class || type == String.class || Number.class.isAssignableFrom(type)
				|| type == Boolean.class || type == Character.class || type == BigDecimal.class
				|| type == BigInteger.class || Temporal.class.isAssignableFrom(type)
				|| Date.class.isAssignableFrom(type) || type == UUID.class || type == byte[].class || type.isEnum()
				|| type == Object.class || type.getName().startsWith("java.time.");
	}

	Object instantiate(final Object[] values) throws ReflectiveOperationException {
		try {
			if (kind == Kind.RECORD) {
				return constructor.newInstance(values);
			}
			return constructor.newInstance();
		} catch (final InvocationTargetException e) {
			throw e;
		}
	}

	List<String> describe() {
		final List<String> result = new ArrayList<>();
		result.add("Result type " + type.getName() + " (" + kind.name().toLowerCase() + ")");
		if (!properties.isEmpty()) {
			result.add("Required properties: " + String.join(", ", properties.keySet()));
		}
		return result;
	}

	/**
	 * A writable property or record component.
	 */
	record Property(String name, Class<?> type, Type genericType, int componentIndex, Method setter, Field field) {

		void set(final Object target, final Object value) throws ReflectiveOperationException {
			if (setter != null) {
				setter.invoke(target, value);
			} else {
				field.set(target, value);
			}
		}
	}
}
