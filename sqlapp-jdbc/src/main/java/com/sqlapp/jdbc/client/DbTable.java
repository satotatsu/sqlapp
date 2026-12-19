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

/**
 * Optional table mapping of a persistence entity. Without it the table name is
 * the class simple name in snake_case, resolved against the registered Schema
 * (exact match first, then a unique case-insensitive match).
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface DbTable {
	/** Table name; empty means the naming convention. */
	String value() default "";

	/** Schema name; empty means any schema with a unique match. */
	String schema() default "";

	/** Catalog name; empty means any catalog with a unique match. */
	String catalog() default "";

	/**
	 * Primary-key constraint name for a {@link SchemaDeclaration}; empty means
	 * {@code PK_} and the table name for a new key.
	 */
	String primaryKeyName() default "";

	/** Comment of the table for a {@link SchemaDeclaration}. */
	String remarks() default "";
}
