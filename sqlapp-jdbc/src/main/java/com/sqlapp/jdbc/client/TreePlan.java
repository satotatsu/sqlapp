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

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.ForeignKeyConstraint;
import com.sqlapp.data.schemas.SchemaUtils;
import com.sqlapp.data.schemas.Table;

/**
 * A rooted tree of entity bindings compiled from declared relationships: one
 * table per binding, one selected parent foreign key per child table.
 */
final class TreePlan {

	/** A resolved parent-to-child relationship. */
	record Relationship(EntityBinding parent, EntityBinding child, ForeignKeyConstraint foreignKey,
			EntityBinding.DeclaredChildren declaration) {

		/** Child foreign-key column names, in constraint order. */
		List<String> childColumns() {
			return foreignKey.getColumns().stream().map(Column::getName).toList();
		}
	}

	private final EntityBinding root;
	private final List<EntityBinding> bindings;
	private final Map<EntityBinding, Relationship> parentOf;
	private final Map<EntityBinding, List<Relationship>> childrenOf;
	private final Set<ForeignKeyConstraint> foreignKeys;

	private TreePlan(final EntityBinding root, final List<EntityBinding> bindings,
			final Map<EntityBinding, Relationship> parentOf, final Map<EntityBinding, List<Relationship>> childrenOf) {
		this.root = root;
		this.bindings = List.copyOf(bindings);
		this.parentOf = Collections.unmodifiableMap(parentOf);
		this.childrenOf = Collections.unmodifiableMap(childrenOf);
		final Set<ForeignKeyConstraint> set = Collections.newSetFromMap(new IdentityHashMap<>());
		parentOf.values().forEach(r -> set.add(r.foreignKey()));
		this.foreignKeys = Collections.unmodifiableSet(set);
	}

	EntityBinding root() {
		return root;
	}

	List<EntityBinding> bindings() {
		return bindings;
	}

	List<Table> tables() {
		return bindings.stream().map(EntityBinding::table).toList();
	}

	Relationship parentOf(final EntityBinding child) {
		return parentOf.get(child);
	}

	List<Relationship> childrenOf(final EntityBinding parent) {
		return childrenOf.getOrDefault(parent, List.of());
	}

	boolean selects(final ForeignKeyConstraint foreignKey) {
		return foreignKeys.contains(foreignKey);
	}

	boolean contains(final EntityBinding binding) {
		return bindings.contains(binding);
	}

	/**
	 * Resolves the relationship of one declaration against the Schema foreign keys
	 * of the child table.
	 */
	static Relationship resolve(final EntityBinding parent, final EntityBinding child,
			final EntityBinding.DeclaredChildren declaration) {
		final List<ForeignKeyConstraint> candidates = child.table().getConstraints()
				.getForeignKeyConstraints(fk -> SchemaUtils.isSameTable(fk.getRelatedTable(), parent.table())
						&& (declaration.foreignKey().isEmpty() || declaration.foreignKey().equals(fk.getName())));
		if (candidates.size() != 1) {
			throw new MappingException("Relationship " + parent.type().getSimpleName() + " -> "
					+ child.type().getSimpleName() + " needs exactly one foreign key of " + child.tableIdentity()
					+ " to " + parent.tableIdentity()
					+ (declaration.foreignKey().isEmpty() ? "" : " named " + declaration.foreignKey()) + " but found "
					+ candidates.stream().map(ForeignKeyConstraint::getName).toList()
					+ (candidates.size() > 1 ? "; name one with foreignKey" : ""));
		}
		return new Relationship(parent, child, candidates.get(0), declaration);
	}

	/**
	 * Compiles the tree below the root through declared relationships.
	 */
	static TreePlan compile(final EntityBinding root, final Map<EntityBinding, List<Relationship>> relationships) {
		final List<EntityBinding> order = new ArrayList<>();
		final Map<EntityBinding, Relationship> parentOf = new LinkedHashMap<>();
		final Map<EntityBinding, List<Relationship>> childrenOf = new LinkedHashMap<>();
		final Set<String> tables = new HashSet<>();
		final List<EntityBinding> pending = new ArrayList<>();
		pending.add(root);
		while (!pending.isEmpty()) {
			final EntityBinding binding = pending.remove(0);
			if (!tables.add(binding.tableIdentity().toLowerCase(java.util.Locale.ROOT))) {
				throw new MappingException("Table " + binding.tableIdentity() + " appears more than once in the tree"
						+ " of " + root.type().getSimpleName() + "; repeated table paths and cycles are not supported");
			}
			order.add(binding);
			for (final Relationship relationship : relationships.getOrDefault(binding, List.of())) {
				parentOf.put(relationship.child(), relationship);
				childrenOf.computeIfAbsent(binding, b -> new ArrayList<>()).add(relationship);
				pending.add(relationship.child());
			}
		}
		final TreePlan plan = new TreePlan(root, order, parentOf, childrenOf);
		for (final EntityBinding binding : order) {
			final Relationship parent = parentOf.get(binding);
			final Set<String> fkColumns = parent == null ? Set.of() : new HashSet<>(parent.childColumns());
			final List<String> unmapped = binding.unmappedWritableColumns().stream().filter(c -> !fkColumns.contains(c))
					.toList();
			if (!unmapped.isEmpty()) {
				throw new MappingException("Tree writes insert every column of " + binding.tableIdentity() + ", but "
						+ binding.type().getSimpleName() + " does not map " + unmapped);
			}
			for (final EntityBinding.PropertyBinding property : binding.properties()) {
				if (property.generated() && !property.column().isIdentity()
						&& property.column().getSequenceName() == null) {
					throw new MappingException(
							"Tree writes support identity or sequence-backed columns only as generated values; "
									+ binding.type().getSimpleName() + "." + property.name() + " is marked generated");
				}
			}
		}
		return plan;
	}
}
