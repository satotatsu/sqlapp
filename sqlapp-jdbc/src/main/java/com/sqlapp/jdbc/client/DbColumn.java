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

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

import com.sqlapp.data.db.datatype.DataType;

/**
 * Optional column settings of an entity property. Without a name the column is
 * the property name or its snake_case form, resolved against the table.
 * <p>
 * Only {@link #value()} is used at run time. The other elements describe the
 * column for a {@link SchemaDeclaration}; what is not stated there is never
 * guessed for a new column and never changed for an existing one.
 * </p>
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ ElementType.FIELD, ElementType.RECORD_COMPONENT })
public @interface DbColumn {
	/** Column name; empty means the naming convention. */
	String value() default "";

	/**
	 * Data type. {@link DataType#OTHER} (the default) means the type that follows
	 * from the Java type, when there is only one reasonable choice.
	 */
	DataType type() default DataType.OTHER;

	/**
	 * Database type name, for example {@code jsonb}, resolved by the dialect
	 * instead of {@link #type()}.
	 */
	String typeName() default "";

	/** Length of a character or binary type, or precision of a decimal type. */
	long length() default -1;

	/** Scale of a decimal type, or fractional seconds digits of a time type. */
	int scale() default -1;

	/** Whether the column accepts NULL. */
	DbNullability nullable() default DbNullability.UNSPECIFIED;

	/**
	 * Default value as a SQL expression, for example {@code 'NEW'} with its quotes.
	 */
	String defaultValue() default "";

	/** States that the column has no default value, removing an existing one. */
	boolean noDefault() default false;

	/** Comment of the column. */
	String remarks() default "";
}
