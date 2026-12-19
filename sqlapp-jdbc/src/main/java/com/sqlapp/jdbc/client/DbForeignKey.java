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
import java.lang.annotation.Repeatable;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

import com.sqlapp.data.schemas.CascadeRule;

/** Declares a foreign key for a {@link SchemaDeclaration}. */
@Documented
@Repeatable(DbForeignKey.List.class)
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface DbForeignKey {
	/** Constraint name. */
	String name();

	/** Property names of this type, in key order. */
	String[] properties();

	/** The referenced entity type, which must be declared too. */
	Class<?> references();

	/** Property names of the referenced type; empty means its primary key. */
	String[] referencedProperties() default {};

	/** Delete rule; {@link CascadeRule#None} is NO ACTION. */
	CascadeRule onDelete() default CascadeRule.None;

	/** Update rule; {@link CascadeRule#None} is NO ACTION. */
	CascadeRule onUpdate() default CascadeRule.None;

	/** Container of repeated declarations. */
	@Documented
	@Retention(RetentionPolicy.RUNTIME)
	@Target(ElementType.TYPE)
	@interface List {
		DbForeignKey[] value();
	}
}
