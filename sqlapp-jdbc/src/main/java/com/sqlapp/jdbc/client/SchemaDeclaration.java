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

import java.io.StringWriter;
import java.lang.reflect.AnnotatedElement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import javax.xml.stream.XMLStreamException;

import com.sqlapp.data.diagnostics.FingerprintBuilder;
import com.sqlapp.data.schemas.Catalog;
import com.sqlapp.data.schemas.ColumnRenameDeclarations;
import com.sqlapp.data.schemas.DbCommonObject;
import com.sqlapp.data.schemas.Schema;

/**
 * Declares tables in Java and compiles them to the Schema model.
 *
 * <pre>{@code
 * var result = SchemaDeclaration.builder().declare(Employee.class, Department.class).build().compile(baseline,
 * 		previousScope);
 * result.candidate().writeXml(file);
 * }</pre>
 * <p>
 * The classes use the same annotations and naming rules as
 * {@link SqlappJdbcClient.Builder#register(Class...)}, plus the DDL elements of
 * {@link DbColumn}, {@link DbGenerated}, {@link DbUnique}, {@link DbIndex} and
 * {@link DbForeignKey}. Compiling reads no database and runs no DDL.
 * </p>
 * <ul>
 * <li>Objects of the baseline that are not declared are preserved.</li>
 * <li>Attributes that are not stated keep their baseline value. A new column
 * needs complete information: for example, a {@code String} needs a
 * length.</li>
 * <li>Removing a property or class drops nothing; use
 * {@link Builder#drop(SchemaDrop...)} or {@link Builder#completeScope()}.</li>
 * <li>A rename is never inferred; use
 * {@link Builder#columnRenames(ColumnRenameDeclarations)}.</li>
 * </ul>
 */
public final class SchemaDeclaration {

	/** Letter case of table and column names that follow the naming convention. */
	public enum NameCase {
		/** {@code order_line}, the default. */
		LOWER,
		/** {@code ORDER_LINE}. */
		UPPER
	}

	final List<EntityMapping<?>> mappings;
	final List<DbCommonObject<?>> supplements;
	final List<SchemaDrop> drops;
	final ColumnRenameDeclarations renames;
	final boolean completeScope;
	final NameCase nameCase;
	final String defaultSchema;
	final String productName;
	final int productMajorVersion;
	final int productMinorVersion;

	private SchemaDeclaration(final Builder builder) {
		this.mappings = List.copyOf(builder.mappings.values());
		this.supplements = List.copyOf(builder.supplements);
		this.drops = List.copyOf(builder.drops);
		this.renames = builder.renames;
		this.completeScope = builder.completeScope;
		this.nameCase = builder.nameCase;
		this.defaultSchema = builder.defaultSchema;
		this.productName = builder.productName;
		this.productMajorVersion = builder.productMajorVersion;
		this.productMinorVersion = builder.productMinorVersion;
	}

	public static Builder builder() {
		return new Builder();
	}

	/**
	 * A digest of everything that this declaration states: types, annotations,
	 * supplements, drops, renames and settings. It does not cover the baseline and
	 * the previous scope. Equal inputs give the same value in every run.
	 */
	public String fingerprint() {
		final FingerprintBuilder builder = new FingerprintBuilder();
		builder.startList(mappings.size());
		for (final EntityMapping<?> mapping : mappings) {
			builder.add(mapping.describe());
			addAnnotations(builder, mapping.type());
			final List<EntityBinding.Candidate> properties = EntityBinding.candidates(mapping.type());
			builder.startList(properties.size());
			for (final EntityBinding.Candidate property : properties) {
				builder.add(property.name()).add(property.type().getName());
				addAnnotations(builder, property.element());
			}
		}
		builder.startList(supplements.size());
		for (final DbCommonObject<?> supplement : supplements) {
			final StringWriter xml = new StringWriter();
			try {
				supplement.writeXml(xml);
			} catch (final XMLStreamException e) {
				throw new SqlappJdbcException("Cannot write the supplemental Schema: " + e.getMessage(), e);
			}
			builder.add(xml.toString());
		}
		builder.startList(drops.size());
		drops.forEach(drop -> builder.add(drop.catalog()).add(drop.toString()));
		builder.startList(renames.declarations().size());
		renames.declarations().forEach(rename -> builder.add(rename.toString()));
		return builder.add(completeScope).add(nameCase.name()).add(defaultSchema).add(productName)
				.add((long) productMajorVersion).add((long) productMinorVersion).sha256();
	}

	private static void addAnnotations(final FingerprintBuilder builder, final AnnotatedElement element) {
		final List<String> annotations = Arrays.stream(element.getAnnotations())
				.filter(a -> a.annotationType().getPackage() == DbTable.class.getPackage()).map(Object::toString)
				.sorted().toList();
		builder.startList(annotations.size());
		annotations.forEach(builder::add);
	}

	/** Compiles the declarations alone, for a new database. */
	public SchemaDeclarationResult compile() {
		return compile(null, ManagedScope.EMPTY);
	}

	/**
	 * Overlays the declarations on a copy of the baseline.
	 *
	 * @param baseline      the current schema as a Catalog, a SchemaCollection or a
	 *                      Schema, for example read from exported Schema XML; null
	 *                      for a new database
	 * @param previousScope the scope returned by the previous run, or
	 *                      {@link ManagedScope#EMPTY}
	 * @throws SchemaDeclarationException listing every problem found
	 */
	public SchemaDeclarationResult compile(final DbCommonObject<?> baseline, final ManagedScope previousScope) {
		return new SchemaDeclarationCompiler(this, baseline, Objects.requireNonNull(previousScope, "previousScope"))
				.compile();
	}

	/** Builder of {@link SchemaDeclaration}. */
	public static final class Builder {
		private final Map<Class<?>, EntityMapping<?>> mappings = new LinkedHashMap<>();
		private final List<DbCommonObject<?>> supplements = new ArrayList<>();
		private final List<SchemaDrop> drops = new ArrayList<>();
		private ColumnRenameDeclarations renames = ColumnRenameDeclarations.EMPTY;
		private boolean completeScope;
		private NameCase nameCase = NameCase.LOWER;
		private String defaultSchema;
		private String productName;
		private int productMajorVersion;
		private int productMinorVersion;

		private Builder() {
		}

		/** Declares the tables of these types, in this order. */
		public Builder declare(final Class<?>... types) {
			for (final Class<?> type : types) {
				declare(EntityMapping.of(type));
			}
			return this;
		}

		/**
		 * Declares a table with a programmatic mapping, whose names and markers
		 * override the annotations. Supply column types in a supplement.
		 */
		public Builder declare(final EntityMapping<?> mapping) {
			mappings.put(mapping.type(), mapping);
			return this;
		}

		/**
		 * Adds Schema objects that complete the declarations: missing column details,
		 * check constraints, partitioning, or whole tables, views, sequences and other
		 * objects. An attribute stated differently here and in Java is an error.
		 */
		public Builder supplement(final Catalog catalog) {
			supplements.add(Objects.requireNonNull(catalog, "catalog"));
			return this;
		}

		/** Adds the objects of one schema; see {@link #supplement(Catalog)}. */
		public Builder supplement(final Schema schema) {
			supplements.add(Objects.requireNonNull(schema, "schema"));
			return this;
		}

		/** Drops objects of managed tables explicitly. */
		public Builder drop(final SchemaDrop... values) {
			drops.addAll(Arrays.asList(values));
			return this;
		}

		/**
		 * States that the declarations list every managed object: objects of the
		 * previous scope that are no longer declared are dropped. Objects outside the
		 * scope are still preserved.
		 */
		public Builder completeScope() {
			this.completeScope = true;
			return this;
		}

		/** Column renames, the same declarations that the schema diff uses. */
		public Builder columnRenames(final ColumnRenameDeclarations declarations) {
			this.renames = Objects.requireNonNull(declarations, "declarations");
			return this;
		}

		/** Letter case of new names that follow the naming convention. */
		public Builder nameCase(final NameCase value) {
			this.nameCase = Objects.requireNonNull(value, "value");
			return this;
		}

		/**
		 * Schema of tables that name none. Not needed when the baseline has exactly one
		 * schema.
		 */
		public Builder defaultSchema(final String name) {
			this.defaultSchema = Objects.requireNonNull(name, "name");
			return this;
		}

		/**
		 * The target database, needed when there is no baseline that names it. It is
		 * stored in the candidate, where the DDL generation reads it.
		 */
		public Builder database(final String name, final int majorVersion, final int minorVersion) {
			this.productName = Objects.requireNonNull(name, "name");
			this.productMajorVersion = majorVersion;
			this.productMinorVersion = minorVersion;
			return this;
		}

		public SchemaDeclaration build() {
			return new SchemaDeclaration(this);
		}
	}
}
