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

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;

import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Row;
import com.sqlapp.data.schemas.UniqueConstraint;
import com.sqlapp.jdbc.client.EntityBinding.PropertyBinding;
import com.sqlapp.jdbc.sql.JdbcTreeDataSession;

/**
 * Callback-scoped session of one tree execution, created by
 * {@link SqlappJdbcClient#execute(Class, java.util.function.Consumer)}.
 * <p>
 * <b>Creating trees.</b> {@link #newEntity(Supplier)} registers a new root and
 * {@link #newEntity(Object, Supplier)} a child of a parent of this session;
 * neither runs SQL immediately. The application may fill the current root and
 * its descendants after {@code newEntity} returns. Starting the next root seals
 * the previous one: its mapped values are captured, and later changes to it are
 * not written. Roots are executed in batches by the tree executor, parent
 * first, with generated parent keys propagated to children. Do not rely on a
 * generated key being available inside the callback.
 * </p>
 * <p>
 * <b>Traversing trees.</b> {@link #select(Class, String, Map)} registers the
 * root query and {@link #select(Class)} the child reads; then
 * {@link #next(Class)} advances one type's cursor and {@link #getEntity(Class)}
 * returns the entity of its current row. Selected rows stay unchanged unless
 * marked with {@link #update(Object)}, {@link #update(Object, Object)} or
 * {@link #delete(Object)}. Advancing a cursor seals the entity being left and
 * all of its descendants: marked values are captured then, and the entities can
 * no longer be marked. Child deletes run before parent deletes. Typed traversal
 * runs the root cursor, child reads and writes on one connection. The resolved
 * driver profile is reported in {@link TreeWriteResult#getDiagnostics()}. MySQL
 * Connector/J requires {@code useCursorFetch=true}; without it the first select
 * fails before any query runs. Other drivers are not rejected.
 * </p>
 * <p>
 * The session must not escape the callback, be used from another thread or be
 * used reentrantly.
 * </p>
 */
public final class EntitySession {

	/**
	 * Validation failure inside the session; becomes a {@link TreeWriteException}.
	 */
	static final class SessionFailure extends RuntimeException {
		private static final long serialVersionUID = 1L;
		final WriteException.Reason reason;

		SessionFailure(final WriteException.Reason reason, final String message, final Throwable cause) {
			super(message, cause);
			this.reason = reason;
		}
	}

	private enum Mark {
		NONE, UPDATE, DELETE
	}

	private static final class Node {
		final Object entity;
		final EntityBinding binding;
		final Row row;
		final Node parent;
		final boolean selected;
		final List<Node> children = new ArrayList<>();
		boolean sealed;
		Mark mark = Mark.NONE;
		/** Captured replacement values of a record update, by column. */
		Map<String, Object> replacement;

		Node(final Object entity, final EntityBinding binding, final Row row, final Node parent,
				final boolean selected) {
			this.entity = entity;
			this.binding = binding;
			this.row = row;
			this.parent = parent;
			this.selected = selected;
			if (parent != null) {
				parent.children.add(this);
			}
		}
	}

	private final SqlappJdbcClient client;
	private final TreePlan plan;
	private final JdbcTreeDataSession tree;
	private final Connection connection;
	private final List<String> diagnostics;
	private final Thread owner = Thread.currentThread();
	private final Map<Object, Node> nodes = new IdentityHashMap<>();
	/** Entities of executed root batches, which must not be registered again. */
	private final WeakIdentitySet executed = new WeakIdentitySet();
	private final Set<Row> insertedRows = Collections.newSetFromMap(new IdentityHashMap<>());
	private final List<Node> pendingWriteBack = new ArrayList<>();
	private final Map<Object, Map<String, Object>> generated = new IdentityHashMap<>();
	private final Set<EntityBinding> selections = Collections.newSetFromMap(new IdentityHashMap<>());
	private final Map<EntityBinding, Node> current = new IdentityHashMap<>();
	private Node currentRoot;
	private boolean active;
	private boolean supplying;
	private boolean started;
	private boolean profileChecked;
	private int rootCount;
	private int insertCount;
	private int updateCount;
	private int deleteCount;

	EntitySession(final SqlappJdbcClient client, final TreePlan plan, final JdbcTreeDataSession tree,
			final Connection connection, final List<String> diagnostics) {
		this.client = client;
		this.plan = plan;
		this.tree = tree;
		this.connection = connection;
		this.diagnostics = diagnostics;
	}

	// ---- creation
	// -----------------------------------------------------------------

	/**
	 * Calls the supplier once and registers the returned entity as a new root for
	 * insertion, sealing the previous root. Not available while the root type is
	 * selected for traversal.
	 */
	public <T> T newEntity(final Supplier<T> supplier) {
		requireActive();
		Objects.requireNonNull(supplier, "supplier");
		if (selections.contains(plan.root())) {
			throw invalid("The root " + plan.root().type().getSimpleName() + " is selected for traversal; new roots"
					+ " cannot be created while its cursor is open. Add children to selected rows with"
					+ " newEntity(parent, ...), or create roots in a separate execute call");
		}
		start();
		final T entity = supplied(supplier);
		final EntityBinding binding = binding(entity);
		if (binding != plan.root()) {
			throw invalid(binding.type().getSimpleName() + " is not the root " + plan.root().type().getSimpleName()
					+ " of this session; pass its parent to newEntity(parent, ...)");
		}
		sealCurrentRoot();
		final Row row = newRow(binding);
		final Node node = registerInsert(entity, binding, row, null);
		currentRoot = node;
		rootCount++;
		return entity;
	}

	/**
	 * Calls the supplier once and registers the returned entity as a child of the
	 * parent for insertion. The parent must belong to this session and still be
	 * active: created below the current root, or a selected row on the current
	 * traversal path that is not marked for delete.
	 */
	public <T> T newEntity(final Object parent, final Supplier<T> supplier) {
		requireActive();
		Objects.requireNonNull(parent, "parent");
		Objects.requireNonNull(supplier, "supplier");
		start();
		final Node parentNode = nodes.get(parent);
		if (parentNode == null) {
			throw invalid("The parent " + parent.getClass().getSimpleName() + " was not created in this session");
		}
		if (parentNode.sealed) {
			throw invalid("The parent " + parent.getClass().getSimpleName()
					+ " belongs to a sealed root; children can be added only below the current root");
		}
		for (Node ancestor = parentNode; ancestor != null; ancestor = ancestor.parent) {
			if (ancestor.mark == Mark.DELETE) {
				throw invalid((ancestor == parentNode ? "The parent " : "The ancestor ")
						+ ancestor.binding.type().getSimpleName() + " is marked for delete; children cannot be added"
						+ " below it");
			}
		}
		final T entity = supplied(supplier);
		final EntityBinding binding = binding(entity);
		final TreePlan.Relationship relationship = plan.parentOf(binding);
		if (relationship == null || relationship.parent() != parentNode.binding) {
			throw invalid(binding.type().getSimpleName() + " is not a declared child of "
					+ parentNode.binding.type().getSimpleName() + " in this tree");
		}
		final Row row = newRow(binding);
		row.setParentRow(parentNode.row);
		registerInsert(entity, binding, row, parentNode);
		return entity;
	}

	// ---- traversal
	// ----------------------------------------------------------------

	/**
	 * Registers the root query, a comment-SQL template evaluated once with a
	 * snapshot of the parameters. Only the root type accepts parameters; a child
	 * query receives the current root batch rows as its context.
	 */
	public void select(final Class<?> type, final String sql, final Map<String, ?> parameters) {
		Objects.requireNonNull(sql, "sql");
		Objects.requireNonNull(parameters, "parameters");
		final EntityBinding binding = prepareSelect(type);
		if (binding != plan.root()) {
			throw invalid("Only the root query takes parameters; the query of " + type.getSimpleName()
					+ " receives the current root batch rows. Use select(" + type.getSimpleName() + ".class, sql)");
		}
		tree.select(binding.table(), sql, new LinkedHashMap<>(parameters));
		selections.add(binding);
	}

	/**
	 * Registers a comment-SQL query for a type. A child query must return the
	 * relationship columns and restrict itself to the current root batch, as the
	 * tree executor's child-query contract requires.
	 */
	public void select(final Class<?> type, final String sql) {
		Objects.requireNonNull(sql, "sql");
		final EntityBinding binding = prepareSelect(type);
		tree.select(binding.table(), sql);
		selections.add(binding);
	}

	/**
	 * Registers a read through the Schema SQL factory: the whole root table in
	 * primary-key order, or the children of the current root batch.
	 */
	public void select(final Class<?> type) {
		final EntityBinding binding = prepareSelect(type);
		tree.select(binding.table());
		selections.add(binding);
	}

	/**
	 * Advances the cursor of the type. A child cursor enumerates the children of
	 * the current row of its parent type, which must be active. Before moving, the
	 * entity being left and its descendants are sealed.
	 *
	 * @return true when a row is current; then {@link #getEntity(Class)} returns
	 *         its entity
	 */
	public boolean next(final Class<?> type) {
		requireActive();
		Objects.requireNonNull(type, "type");
		final EntityBinding binding = client.binding(type);
		if (!plan.contains(binding)) {
			throw invalid(type.getSimpleName() + " is not part of the tree of " + plan.root().type().getSimpleName());
		}
		if (!selections.contains(binding)) {
			throw invalid(type.getSimpleName() + " has not been selected; call select(" + type.getSimpleName()
					+ ".class, ...) before next");
		}
		if (!started) {
			validateSelections();
		}
		start();
		final TreePlan.Relationship relationship = plan.parentOf(binding);
		final Node parent = relationship == null ? null : current.get(relationship.parent());
		if (relationship != null && parent == null) {
			throw invalid("next(" + type.getSimpleName() + ") needs a current "
					+ relationship.parent().type().getSimpleName() + "; call next("
					+ relationship.parent().type().getSimpleName() + ".class) first and check that it returned true");
		}
		final Node leaving = current.remove(binding);
		if (leaving != null) {
			seal(leaving);
		}
		if (relationship == null) {
			currentRoot = null;
		}
		try {
			while (tree.next(binding.table())) {
				final Row row = tree.getRow(binding.table());
				if (insertedRows.contains(row)) {
					continue;
				}
				row.unchanged();
				final Object entity = binding.materialize(row::get, client.converters());
				final Node node = new Node(entity, binding, row, parent, true);
				nodes.put(entity, node);
				current.put(binding, node);
				if (relationship == null) {
					currentRoot = node;
				}
				return true;
			}
			return false;
		} catch (final SQLException e) {
			throw new SessionFailure(WriteException.Reason.EXECUTION_FAILED, "Tree traversal failed: " + e.getMessage(),
					e);
		}
	}

	/**
	 * Returns the entity of the current row of the type; the same instance on every
	 * call until the cursor moves.
	 *
	 * @throws TreeWriteException via the execution when no row is current
	 */
	public <T> T getEntity(final Class<T> type) {
		requireActive();
		Objects.requireNonNull(type, "type");
		final Node node = current.get(client.binding(type));
		if (node == null) {
			throw invalid("No current " + type.getSimpleName() + ": call next(" + type.getSimpleName()
					+ ".class) and use the entity only while it returns true");
		}
		return type.cast(node.entity);
	}

	// ---- explicit writes
	// ----------------------------------------------------------

	/**
	 * Marks a selected mutable entity for UPDATE of its mapped non-key columns;
	 * values are captured when it is sealed. Repeated marking is idempotent. A
	 * newly created entity keeps its INSERT. Keys and parent relationship columns
	 * must not change.
	 */
	public void update(final Object entity) {
		final Node node = activeNode(entity, "update");
		if (!node.selected) {
			return;
		}
		if (node.binding.isRecord()) {
			throw invalid(node.binding.type().getSimpleName()
					+ " is a record; pass its replacement with update(original, replacement)");
		}
		markUpdate(node);
	}

	/**
	 * Marks a selected record for UPDATE with the non-key values of a replacement
	 * of the same type, captured now. The complete primary key and parent
	 * relationship values must be unchanged. Both records stay unchanged; repeated
	 * replacement replaces the pending values.
	 */
	public <T extends Record> void update(final T original, final T replacement) {
		Objects.requireNonNull(replacement, "replacement");
		final Node node = activeNode(original, "update");
		if (!node.selected) {
			throw invalid(
					"update(original, replacement) applies to selected records; " + node.binding.type().getSimpleName()
							+ " was created in this session, so construct it with its final values");
		}
		if (replacement.getClass() != original.getClass()) {
			throw invalid("The replacement of a " + original.getClass().getSimpleName()
					+ " must have the same type, not " + replacement.getClass().getSimpleName());
		}
		if (nodes.containsKey(replacement) && replacement != original) {
			throw invalid("The replacement must not be an entity of this session");
		}
		final Map<String, Object> values = capture(node, replacement);
		markUpdate(node);
		node.replacement = values;
	}

	/**
	 * Marks a selected entity for DELETE by its original primary key; non-key edits
	 * are not written. Supersedes a pending update. Children are not deleted
	 * implicitly: mark them too, or the database foreign key decides.
	 */
	public void delete(final Object entity) {
		final Node node = activeNode(entity, "delete");
		if (!node.selected) {
			throw invalid("This " + node.binding.type().getSimpleName()
					+ " was created in this session and has not been inserted; omit its creation instead of deleting it");
		}
		requirePrimaryKey(node, "delete");
		if (hasCreatedDescendant(node)) {
			throw invalid("Cannot delete a " + node.binding.type().getSimpleName()
					+ " after adding children to it or below it in this session");
		}
		if (node.mark == Mark.UPDATE) {
			updateCount--;
		}
		if (node.mark != Mark.DELETE) {
			deleteCount++;
		}
		node.mark = Mark.DELETE;
		node.replacement = null;
	}

	private static void requirePrimaryKey(final Node node, final String operation) {
		final UniqueConstraint primaryKey = node.binding.table().getPrimaryKeyConstraint();
		if (primaryKey == null || primaryKey.getColumns().isEmpty()) {
			throw new SessionFailure(WriteException.Reason.UNSUPPORTED,
					"Cannot " + operation + " a " + node.binding.type().getSimpleName() + ": "
							+ node.binding.table().getName() + " has no primary key to match the row",
					null);
		}
		for (final var column : primaryKey.getColumns()) {
			if (!present(node.row, column.getName()) || node.row.get(column.getName()) == null) {
				throw invalid("Cannot " + operation + " a " + node.binding.type().getSimpleName()
						+ ": its selected row has no value for the primary-key column " + column.getName());
			}
		}
	}

	private static boolean hasCreatedDescendant(final Node node) {
		return node.children.stream().anyMatch(child -> !child.selected || hasCreatedDescendant(child));
	}

	// ---- graph insertion
	// ----------------------------------------------------------

	/**
	 * Registers a root and every descendant reachable through declared collections.
	 */
	void insertGraph(final Object root) {
		final Object registered = newEntity(() -> root);
		addChildren(registered);
	}

	private void addChildren(final Object parent) {
		final Node parentNode = nodes.get(parent);
		for (final TreePlan.Relationship relationship : plan.childrenOf(parentNode.binding)) {
			final EntityBinding.DeclaredChildren declaration = relationship.declaration();
			if (declaration.property() == null) {
				continue;
			}
			final Object value = declaration.accessor().get(parent);
			if (value == null) {
				continue;
			}
			for (final Object child : (Collection<?>) value) {
				if (child == null) {
					throw invalid("Child collection " + parentNode.binding.type().getSimpleName() + "."
							+ declaration.property() + " contains null");
				}
				newEntity(parent, () -> child);
				addChildren(child);
			}
		}
	}

	// ---- lifecycle
	// ----------------------------------------------------------------

	void open() {
		active = true;
	}

	void close() {
		active = false;
	}

	/** Seals the remaining active entities after successful callback completion. */
	void sealAll() {
		sealCurrentRoot();
	}

	int entityCount() {
		return insertCount;
	}

	int rootCount() {
		return rootCount;
	}

	int updateCount() {
		return updateCount;
	}

	int deleteCount() {
		return deleteCount;
	}

	Map<Object, Map<String, Object>> generated() {
		return generated;
	}

	/**
	 * Writes generated keys and propagated foreign keys of executed rows back to
	 * mutable entities and records them for the result. Called by the tree executor
	 * after each root batch.
	 */
	void writeBack() {
		for (final Node node : pendingWriteBack) {
			final Map<String, Object> values = new LinkedHashMap<>();
			final List<String> fkColumns = foreignKeyColumns(node.binding);
			for (final PropertyBinding property : node.binding.properties()) {
				final String column = property.column().getName();
				final boolean fk = fkColumns.contains(column);
				if (!property.generated() && !fk) {
					continue;
				}
				final Object raw = node.row.get(column);
				if (raw == null) {
					continue;
				}
				final Object value = client.converters().convertObject(raw, EntityBinding.boxed(property.javaType()));
				values.put(column, value);
				if (!node.binding.isRecord() && property.canAssign() && property.get(node.entity) == null) {
					try {
						property.set(node.entity, value);
					} catch (final RuntimeException e) {
						throw new SessionFailure(WriteException.Reason.GENERATED_VALUES, "Cannot write " + column
								+ " back to " + node.binding.type().getSimpleName() + ": " + e.getMessage(), e);
					}
				}
			}
			if (!values.isEmpty()) {
				generated.put(node.entity, values);
			}
		}
		pendingWriteBack.clear();
		release();
	}

	/**
	 * Forgets the sealed entities and rows of the executed root batch, so that
	 * memory stays bounded by the root batch instead of growing with every
	 * processed row. Only the generated values kept for the result remain.
	 */
	private void release() {
		nodes.values().removeIf(node -> {
			if (!node.sealed) {
				return false;
			}
			insertedRows.remove(node.row);
			executed.add(node.entity);
			node.children.clear();
			return true;
		});
	}

	/** Entities and rows still referenced by the session; for tests. */
	int retainedEntityCount() {
		return nodes.size();
	}

	// ---- internal
	// -------------------------------------------------------------------

	private void requireActive() {
		if (!active) {
			throw new IllegalStateException("Use the entity session only inside its execute callback");
		}
		if (Thread.currentThread() != owner) {
			throw new IllegalStateException("The entity session must be used on the thread that started it");
		}
		if (supplying) {
			throw new IllegalStateException("The entity session must not be used inside a newEntity supplier");
		}
	}

	private void start() {
		started = true;
	}

	private EntityBinding prepareSelect(final Class<?> type) {
		requireActive();
		Objects.requireNonNull(type, "type");
		if (started) {
			throw invalid("Register every select(...) before the first next(...) or newEntity(...)");
		}
		final EntityBinding binding = client.binding(type);
		if (!plan.contains(binding)) {
			throw invalid(type.getSimpleName() + " is not part of the tree of " + plan.root().type().getSimpleName());
		}
		if (selections.contains(binding)) {
			throw invalid(type.getSimpleName() + " is already selected");
		}
		if (!profileChecked) {
			try {
				diagnostics.add(TreeTraversalProfiles.resolve(connection).describe());
			} catch (final StreamingConfigurationException e) {
				throw new SessionFailure(WriteException.Reason.UNSUPPORTED, e.getMessage(), e);
			} catch (final SQLException e) {
				throw new SessionFailure(WriteException.Reason.EXECUTION_FAILED,
						"Cannot read the driver information: " + e.getMessage(), e);
			}
			profileChecked = true;
		}
		return binding;
	}

	private void validateSelections() {
		for (final EntityBinding binding : selections) {
			for (TreePlan.Relationship relationship = plan.parentOf(binding); relationship != null; relationship = plan
					.parentOf(relationship.parent())) {
				if (!selections.contains(relationship.parent())) {
					throw invalid(binding.type().getSimpleName() + " is selected, but its ancestor "
							+ relationship.parent().type().getSimpleName() + " is not; select every ancestor");
				}
			}
		}
	}

	private <T> T supplied(final Supplier<T> supplier) {
		final T entity;
		supplying = true;
		try {
			entity = supplier.get();
		} finally {
			supplying = false;
		}
		if (entity == null) {
			throw invalid("newEntity supplier returned null");
		}
		return entity;
	}

	private EntityBinding binding(final Object entity) {
		final EntityBinding binding = client.binding(entity.getClass());
		if (!plan.contains(binding)) {
			throw invalid(entity.getClass().getSimpleName() + " is not part of the tree of "
					+ plan.root().type().getSimpleName());
		}
		if (nodes.containsKey(entity) || executed.contains(entity)) {
			throw invalid("This " + entity.getClass().getSimpleName()
					+ " instance is already registered; shared or repeated instances are not supported");
		}
		return binding;
	}

	private Node activeNode(final Object entity, final String operation) {
		requireActive();
		Objects.requireNonNull(entity, "entity");
		final Node node = nodes.get(entity);
		if (node == null) {
			throw invalid(operation + " accepts only active entities of this session; this "
					+ entity.getClass().getSimpleName() + " is detached or was sealed and executed in an earlier root"
					+ " batch. Use the client's " + operation + " method for a detached entity");
		}
		if (node.sealed) {
			throw invalid("This " + entity.getClass().getSimpleName()
					+ " is sealed: its cursor or an ancestor's cursor has moved on, so it can no longer be changed");
		}
		return node;
	}

	private void markUpdate(final Node node) {
		if (node.mark == Mark.DELETE) {
			throw invalid("This " + node.binding.type().getSimpleName() + " is already marked for delete");
		}
		final List<String> missing = new ArrayList<>();
		for (final Column column : node.binding.table().getColumns()) {
			if (column.getFormula() == null && !present(node.row, column.getName())) {
				missing.add(column.getName());
			}
		}
		if (!missing.isEmpty()) {
			throw new SessionFailure(WriteException.Reason.UNSUPPORTED,
					"The selection of " + node.binding.table().getName() + " lacks the columns " + missing
							+ ", so its rows are read-only; select every column to update them",
					null);
		}
		requirePrimaryKey(node, "update");
		if (node.mark == Mark.NONE) {
			updateCount++;
		}
		node.mark = Mark.UPDATE;
	}

	private static boolean present(final Row row, final String column) {
		return row.getValues() != null && !row.isUnset(row.getTable().getColumns().get(column));
	}

	/**
	 * Reads the writable values of an entity for an UPDATE, rejecting key changes.
	 */
	private Map<String, Object> capture(final Node node, final Object source) {
		final List<String> fkColumns = foreignKeyColumns(node.binding);
		final Map<String, Object> values = new LinkedHashMap<>();
		for (final PropertyBinding property : node.binding.properties()) {
			final String column = property.column().getName();
			final Object value = property.get(source);
			if (property.key() || fkColumns.contains(column)) {
				final Object original = node.row.get(column);
				final Object converted = original == null ? null
						: client.converters().convertObject(original, EntityBinding.boxed(property.javaType()));
				if (!Objects.equals(converted, value)) {
					throw invalid(
							node.binding.type().getSimpleName() + "." + property.name() + " changed from " + converted
									+ " to " + value + "; " + (property.key() ? "primary-key" : "parent relationship")
									+ " columns cannot be updated through the session");
				}
				continue;
			}
			if (!property.writable() || property.generated()) {
				continue;
			}
			values.put(column, value);
		}
		return values;
	}

	private Row newRow(final EntityBinding binding) {
		try {
			return tree.newRow(binding.table());
		} catch (final SQLException e) {
			throw new SessionFailure(WriteException.Reason.EXECUTION_FAILED, "Tree batch failed: " + e.getMessage(), e);
		}
	}

	private Node registerInsert(final Object entity, final EntityBinding binding, final Row row, final Node parent) {
		final Node node = new Node(entity, binding, row, parent, false);
		nodes.put(entity, node);
		insertedRows.add(row);
		insertCount++;
		return node;
	}

	private void sealCurrentRoot() {
		if (currentRoot != null) {
			seal(currentRoot);
			currentRoot = null;
		}
	}

	/** Seals a node and its descendants, parent first, capturing their values. */
	private void seal(final Node node) {
		if (node.sealed) {
			return;
		}
		if (node.selected) {
			applyMark(node);
		} else {
			snapshot(node);
			pendingWriteBack.add(node);
		}
		node.sealed = true;
		if (current.get(node.binding) == node) {
			current.remove(node.binding);
		}
		for (final Node child : node.children) {
			seal(child);
		}
		if (node.mark == Mark.DELETE) {
			rejectUpdatesBelow(node, node);
		}
	}

	private static void rejectUpdatesBelow(final Node deleted, final Node node) {
		for (final Node child : node.children) {
			if (child.mark == Mark.UPDATE) {
				throw invalid("A " + child.binding.type().getSimpleName() + " is marked for update below a "
						+ deleted.binding.type().getSimpleName() + " marked for delete; the update would not run."
						+ " Mark the child for delete or do not delete its parent");
			}
			rejectUpdatesBelow(deleted, child);
		}
	}

	private void applyMark(final Node node) {
		switch (node.mark) {
		case UPDATE -> {
			final Map<String, Object> values = node.replacement != null ? node.replacement : capture(node, node.entity);
			values.forEach(node.row::put);
			node.row.update();
		}
		case DELETE -> node.row.delete();
		case NONE -> {
		}
		}
	}

	private List<String> foreignKeyColumns(final EntityBinding binding) {
		final TreePlan.Relationship relationship = plan.parentOf(binding);
		return relationship == null ? List.of() : relationship.childColumns();
	}

	/**
	 * Captures the mapped values of a created node into its row and marks it for
	 * INSERT.
	 */
	private void snapshot(final Node node) {
		final TreePlan.Relationship relationship = plan.parentOf(node.binding);
		final List<String> fkColumns = foreignKeyColumns(node.binding);
		for (final PropertyBinding property : node.binding.properties()) {
			if (!property.writable()) {
				continue;
			}
			final String column = property.column().getName();
			final Object value = property.get(node.entity);
			if (property.generated()) {
				if (value != null) {
					throw invalid(node.binding.type().getSimpleName() + "." + property.name()
							+ " is generated by the database; leave it null");
				}
				continue;
			}
			final int fkIndex = fkColumns.indexOf(column);
			if (fkIndex >= 0) {
				checkForeignKey(node, relationship, fkIndex, property, value);
				continue;
			}
			node.row.put(column, value);
		}
		node.row.insert();
	}

	private void checkForeignKey(final Node node, final TreePlan.Relationship relationship, final int index,
			final PropertyBinding property, final Object value) {
		if (value == null) {
			return;
		}
		final String parentColumnName = relatedColumn(relationship, index);
		final Object parentValue = keyValue(node.parent, parentColumnName);
		if (parentValue == null) {
			throw invalid(node.binding.type().getSimpleName() + "." + property.name() + " is set, but the parent key "
					+ parentColumnName
					+ " is generated; leave the foreign key null, the parent association supplies it");
		}
		final Object converted = client.converters().convertObject(parentValue,
				EntityBinding.boxed(property.javaType()));
		if (!Objects.equals(converted, value)) {
			throw invalid(node.binding.type().getSimpleName() + "." + property.name() + " = " + value
					+ " does not match its parent key " + parentColumnName + " = " + parentValue);
		}
	}

	/**
	 * Value of a key column of a node. The key of an identifying relationship comes
	 * from the parent, so the row of a created node has it only after the
	 * execution.
	 */
	private Object keyValue(final Node node, final String column) {
		final Object value = node.row.get(column);
		final TreePlan.Relationship relationship = plan.parentOf(node.binding);
		if (value != null || relationship == null || node.parent == null) {
			return value;
		}
		final int index = relationship.childColumns().indexOf(column);
		return index < 0 ? null : keyValue(node.parent, relatedColumn(relationship, index));
	}

	private static String relatedColumn(final TreePlan.Relationship relationship, final int index) {
		final var related = relationship.foreignKey().getRelatedColumns().get(index);
		return related.getColumn() != null ? related.getColumn().getName() : related.getName();
	}

	static SessionFailure invalid(final String message) {
		return new SessionFailure(WriteException.Reason.INVALID_INPUT, message, null);
	}
}
