/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core.
 *
 * sqlapp-core is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package com.sqlapp.data.schemas;

import java.util.Collection;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiPredicate;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.schemas.properties.NameProperty;
import com.sqlapp.util.CommonUtils;
import com.sqlapp.util.SeparatedStringBuilder;
import com.sqlapp.util.ToStringBuilder;

/**
 * オブジェクトコレクションの変更状態
 * 
 * @author 竜夫
 * 
 */
public class DbObjectDifferenceCollection extends AbstractDifference<DbObjectCollection<?>> {
	/**
	 * serialVersionUID
	 */
	private static final long serialVersionUID = 6634332562149007807L;

	/**
	 * 子供の比較オブジェクト
	 */
	private List<DbObjectDifference> list = CommonUtils.list();

	protected DbObjectDifferenceCollection(DbObjectCollection<?> original, DbObjectCollection<?> target) {
		this(null, original, target, new EqualsHandler());
	}

	protected DbObjectDifferenceCollection(String propertyName, DbObjectCollection<?> original,
			DbObjectCollection<?> target) {
		this(propertyName, original, target, new EqualsHandler());
	}

	protected DbObjectDifferenceCollection(String propertyName, DbObjectCollection<?> original,
			DbObjectCollection<?> target, EqualsHandler equalsHandler, boolean skipDiff) {
		super(propertyName, original, target, equalsHandler);
		if (!skipDiff) {
			diff();
		}
	}

	protected DbObjectDifferenceCollection(DbObjectCollection<?> original, DbObjectCollection<?> target,
			EqualsHandler equalsHandler) {
		this(null, original, target, equalsHandler, false);
	}

	protected DbObjectDifferenceCollection(String propertyName, DbObjectCollection<?> original,
			DbObjectCollection<?> target, EqualsHandler equalsHandler) {
		this(propertyName, original, target, equalsHandler, false);
	}

	/**
	 * @return whether this diff inferred column renames;
	 *         {@link ColumnRenameDetection#NONE} means that every unmatched column
	 *         is a genuine DROP or ADD
	 */
	public ColumnRenameDetection getColumnRenameDetection() {
		return this.getEqualsHandler() == null ? ColumnRenameDetection.NONE
				: this.getEqualsHandler().getColumnRenameDetection();
	}

	@Override
	public DbObjectDifferenceCollection reverse() {
		DbObjectDifferenceCollection reverse = new DbObjectDifferenceCollection(this.getPropertyName(),
				this.getTarget(), this.getOriginal(), this.getEqualsHandler(), true);
		return reverse;
	}

	/**
	 * 変更されたプロパティを取得します
	 * 
	 * @param propertyName
	 * @param clazz
	 */
	public List<DbObjectPropertyDifference> findModifiedProperties(Dialect dialect, String propertyName,
			Class<? extends DbObject<?>> clazz) {
		List<DbObjectPropertyDifference> result = CommonUtils.list();
		for (DbObjectDifference diff : this.getList()) {
			List<DbObjectPropertyDifference> childResult = diff.findModifiedProperties(dialect, propertyName, clazz);
			result.addAll(childResult);
		}
		return result;
	}

	@Override
	protected void diff() {
		if (!isDbObject(this.getOriginal(), this.getTarget())) {
			return;
		}
		// Routine signatures replace named parameters rather than migrating stored
		// column data. Do not infer column renames or apply column ambiguity guards.
		if (this.getOriginal() instanceof NamedArgumentCollection<?>
				|| this.getTarget() instanceof NamedArgumentCollection<?>) {
			diffObjects();
			return;
		}
		if (isColumns(this.getOriginal(), this.getTarget())) {
			diffColumns();
			return;
		}
		diffObjects();
	}

	@SuppressWarnings("unchecked")
	protected void diffObjects() {
		DbObjectDiff<DbObject<?>> diff = new DbObjectDiff<DbObject<?>>((List<DbObject<?>>) this.getOriginal(),
				(List<DbObject<?>>) this.getTarget(), this.getEqualsHandler());
		int osize = this.getOriginal().size();
		int tsize = this.getTarget().size();
		int i = 0, j = 0;
		while (i < osize || j < tsize) {
			DbObject<?> oobj = null;
			DbObject<?> tobj = null;
			while (i < osize) {
				oobj = this.getOriginal().get(i);
				i++;
				if (diff.getLcs1().containsKey(i - 1)) {
					break;
				}
				if (!excluded(oobj, null)) {
					addDbObjectDifference(new DbObjectDifference(oobj, null, this.getEqualsHandler()));
				}
				oobj = null;
			}
			while (j < tsize) {
				if (oobj != null) {
					if (this.getTarget() instanceof AbstractNamedObjectCollection) {
						tobj = ((AbstractNamedObjectCollection<?>) this.getTarget())
								.find((AbstractNamedObject<?>) oobj);
					}
					if (tobj != null) {
						break;
					}
				}
				tobj = this.getTarget().get(j);
				j++;
				if (diff.getLcs2().containsKey(j - 1)) {
					break;
				}
				if (!excluded(null, tobj)) {
					addDbObjectDifference(new DbObjectDifference(null, tobj, this.getEqualsHandler()));
				}
			}
			if (oobj != null && tobj != null) {
				if (!excluded(oobj, tobj)) {
					addDbObjectDifference(new DbObjectDifference(oobj, tobj, this.getEqualsHandler()));
				}
				continue;
			}
		}
		this.setState(getState(list));
	}

	/**
	 * @return true when the equals handler leaves the pair out of the difference
	 *         entirely, see {@link EqualsHandler#excludes}
	 */
	private boolean excluded(final DbObject<?> original, final DbObject<?> target) {
		final EqualsHandler handler = this.getEqualsHandler();
		return handler != null && handler.excludes((DbObjectCollection<?>) this.getOriginal(),
				(DbObjectCollection<?>) this.getTarget(), original, target);
	}

	@SuppressWarnings("unchecked")
	protected void diffColumns() {
		if (!isColumns(this.getOriginal(), this.getTarget())) {
			return;
		}
		DbObjectDiff<AbstractColumn<?>> diff = new DbObjectDiff<AbstractColumn<?>>(
				(List<AbstractColumn<?>>) this.getOriginal(), (List<AbstractColumn<?>>) this.getTarget(),
				this.getEqualsHandler());
		int osize = this.getOriginal().size();
		int tsize = this.getTarget().size();
		int i = 0, j = 0;
		List<AbstractColumn<?>> added1 = CommonUtils.list();
		List<AbstractColumn<?>> added2 = CommonUtils.list();
		while (i < osize || j < tsize) {
			List<AbstractColumn<?>> removedGap = CommonUtils.list();
			List<AbstractColumn<?>> addedGap = CommonUtils.list();
			AbstractColumn<?> oobj = null;
			AbstractColumn<?> tobj = null;
			while (i < osize) {
				oobj = (AbstractColumn<?>) this.getOriginal().get(i);
				i++;
				if (diff.getLcs1().containsKey(i - 1)) {
					break;
				}
				AbstractColumn<?> tColumn = getColumn((List<AbstractColumn<?>>) this.getTarget(), oobj.getName());
				if (tColumn != null && !diff.getLcs2().containsValue(tColumn) && !added2.contains(tColumn)) {
					DbObjectDifference dbObjectDifference = new DbObjectDifference(oobj, tColumn,
							this.getEqualsHandler());
					addDbObjectDifferenceForColumn(dbObjectDifference);
					added2.add(tColumn);
				} else {
					DbObjectDifference dbObjectDifference = new DbObjectDifference(oobj, null, this.getEqualsHandler());
					addDbObjectDifferenceForColumn(dbObjectDifference);
					if (tColumn == null)
						removedGap.add(oobj);
				}
			}
			while (j < tsize) {
				tobj = (AbstractColumn<?>) this.getTarget().get(j);
				j++;
				if (diff.getLcs2().containsKey(j - 1)) {
					break;
				}
				AbstractColumn<?> oColumn = getColumn((List<AbstractColumn<?>>) this.getOriginal(), tobj.getName());
				if (oColumn != null && !diff.getLcs1().containsValue(oColumn) && !added1.contains(oColumn)) {
					DbObjectDifference dbObjectDifference = new DbObjectDifference(oColumn, tobj,
							this.getEqualsHandler());
					addDbObjectDifferenceForColumn(dbObjectDifference);
					added1.add(oColumn);
				} else {
					DbObjectDifference dbObjectDifference = new DbObjectDifference(null, tobj, this.getEqualsHandler());
					addDbObjectDifferenceForColumn(dbObjectDifference);
					if (oColumn == null)
						addedGap.add(tobj);
				}
			}
			// With INFER, match changed slots before emitting the next common anchor.
			// Otherwise a middle-column rename is mistaken for DROP/ADD while a trailing
			// rename is not. With NONE (the default) the columns stay a DROP and an ADD.
			if (!removedGap.isEmpty() && !addedGap.isEmpty() && this.getEqualsHandler() != null
					&& this.getEqualsHandler().getColumnRenameDetection() == ColumnRenameDetection.INFER) {
				if (removedGap.size() != 1 || addedGap.size() != 1)
					throw new IllegalArgumentException(
							"Ambiguous column changes: split renames from additions/deletions");
				AbstractColumn<?> before = removedGap.getFirst(), after = addedGap.getFirst();
				added1.add(before);
				added2.add(after);
				addDbObjectDifferenceForColumn(new DbObjectDifference(before, after, getEqualsHandler()));
			}
			if (diff.getLcs1().containsKey(i - 1) && diff.getLcs2().containsKey(j - 1) && !added1.contains(oobj)
					&& !added2.contains(tobj)) {
				if (oobj != null && tobj != null) {
					added1.add(oobj);
					added2.add(tobj);
					if (getColumnRenameDetection() != ColumnRenameDetection.INFER
							&& !java.util.Objects.equals(oobj.getName(), tobj.getName())) {
						// The common subsequence can align columns of different names.
						// Without rename inference they are a DROP and an ADD.
						addDbObjectDifferenceForColumn(new DbObjectDifference(oobj, null, this.getEqualsHandler()));
						addDbObjectDifferenceForColumn(new DbObjectDifference(null, tobj, this.getEqualsHandler()));
						continue;
					}
					DbObjectDifference dbObjectDifference = new DbObjectDifference(oobj, tobj, this.getEqualsHandler());
					addDbObjectDifferenceForColumn(dbObjectDifference);
					continue;
				}
			}
		}
		applyDeclaredColumnRenames();
		this.setState(getState(list));
	}

	/**
	 * With EXPLICIT, the walk above treats every new name as a DROP and an ADD.
	 * Replace the DROP and the ADD of each declared pair by one rename, at the
	 * position of the DROP.
	 */
	private void applyDeclaredColumnRenames() {
		final EqualsHandler handler = this.getEqualsHandler();
		if (handler == null) {
			return;
		}
		handler.validateColumnRenameSettings();
		if (handler.getColumnRenameDetection() != ColumnRenameDetection.EXPLICIT
				|| !(this.getOriginal() instanceof ColumnCollection originalColumns)
				|| !(this.getTarget() instanceof ColumnCollection targetColumns)) {
			return;
		}
		final Table originalTable = originalColumns.getParent();
		final Table targetTable = targetColumns.getParent();
		for (final ColumnRenameDeclaration declaration : handler.getColumnRenameDeclarations()
				.forTable(originalTable)) {
			final ColumnRenameDeclarations.Status status = ColumnRenameDeclarations.status(declaration, originalTable,
					targetTable);
			if (ColumnRenameDeclarations.isError(status)) {
				throw new ColumnRenameDeclarationException(ColumnRenameDeclarations.errorMessage(declaration, status));
			}
			if (status != ColumnRenameDeclarations.Status.APPLIES) {
				continue;
			}
			final AbstractColumn<?> before = getColumn(originalColumns, declaration.from());
			final AbstractColumn<?> after = getColumn(targetColumns, declaration.to());
			int dropIndex = -1;
			int addIndex = -1;
			for (int index = 0; index < getList().size(); index++) {
				final DbObjectDifference existing = getList().get(index);
				if (existing.getOriginal() == before && existing.getTarget() == null) {
					dropIndex = index;
				} else if (existing.getOriginal() == null && existing.getTarget() == after) {
					addIndex = index;
				}
			}
			if (dropIndex < 0 || addIndex < 0) {
				throw new IllegalStateException("Declared rename not found in the column diff: " + declaration);
			}
			final DbObjectDifference renamed = new DbObjectDifference(before, after, handler);
			renamed.setParentDifference(this);
			getList().set(dropIndex, renamed);
			getList().remove(addIndex);
		}
	}

	@SuppressWarnings({ "unchecked", "rawtypes" })
	private AbstractColumn<?> getColumn(ColumnCollection columns, String name) {
		return getColumn((Collection) columns, name);
	}

	private AbstractColumn<?> getColumn(Collection<AbstractColumn<?>> columns, String name) {
		for (AbstractColumn<?> column : columns) {
			if (name.equals(column.getName())) {
				return column;
			}
		}
		return null;
	}

	protected boolean isColumns(Object... args) {
		for (Object obj : args) {
			if (obj instanceof AbstractSchemaObjectCollection) {
				for (AbstractSchemaObject<?> o : (AbstractSchemaObjectCollection<?>) obj) {
					if (o instanceof AbstractColumn) {
						return true;
					}
				}
			}
		}
		return false;
	}

	private void addDbObjectDifference(DbObjectDifference dbObjectDifference) {
		dbObjectDifference.setParentDifference(this);
		getList().add(dbObjectDifference);
	}

	private void addDbObjectDifferenceForColumn(DbObjectDifference dbObjectDifference) {
		dbObjectDifference.setParentDifference(this);
		// A matched pair supersedes provisional additions/deletions from the LCS walk.
		// Use identity: equal-looking columns can belong to different positions/owners.
		if (dbObjectDifference.getOriginal() != null && dbObjectDifference.getTarget() != null) {
			getList().removeIf(existing -> existing.getOriginal() == dbObjectDifference.getOriginal()
					&& existing.getTarget() == null
					|| existing.getOriginal() == null && existing.getTarget() == dbObjectDifference.getTarget());
		} else if (getList().stream()
				.anyMatch(existing -> existing.getOriginal() != null && existing.getTarget() != null
						&& (dbObjectDifference.getOriginal() != null
								&& existing.getOriginal() == dbObjectDifference.getOriginal()
								|| dbObjectDifference.getTarget() != null
										&& existing.getTarget() == dbObjectDifference.getTarget()))) {
			return;
		}
		if (!getList().contains(dbObjectDifference)) {
			getList().add(dbObjectDifference);
		}
	}

	/**
	 * 指定したオブジェクト差分コレクションのステートを取得します
	 * 
	 * @param c
	 */
	public static State getState(Collection<DbObjectDifference> c) {
		Set<State> stateSet = EnumSet.noneOf(State.class);
		for (DbObjectDifference obj : c) {
			if (obj.getState().isChanged()) {
				stateSet.add(obj.getState());
			}
		}
		if (stateSet.size() == 0) {
			return State.Unchanged;
		}
		// if (stateSet.size() == 1) {
		// return CommonUtils.first(stateSet);
		// }
		return State.Modified;
	}

	/**
	 * 指定したステータスの要素を取得します
	 * 
	 * @param states
	 */
	public static List<DbObjectDifference> getByStates(Collection<DbObjectDifference> c, State... states) {
		Set<State> set = CommonUtils.set(states);
		List<DbObjectDifference> result = CommonUtils.list();
		for (DbObjectDifference diff : c) {
			if (set.contains(diff.getState())) {
				result.add(diff);
			}
		}
		return result;
	}

	/**
	 * 要素を取得します
	 * 
	 */
	public List<DbObjectDifference> getList() {
		return (List<DbObjectDifference>) list;
	}

	/**
	 * 指定したステータスの要素を取得します
	 * 
	 * @param states
	 */
	public List<DbObjectDifference> getList(State... states) {
		return getByStates(this.list, states);
	}

	public DbObjectDifference find(java.util.function.Function<DbObjectDifference, Boolean> func) {
		for (DbObjectDifference obj : list) {
			if (func.apply(obj)) {
				return obj;
			}
		}
		return null;
	}

	public Map<String, DbObjectDifference> toMap() {
		return toMap(obj -> true);
	}

	public Map<String, DbObjectDifference> toMap(java.util.function.Function<DbObjectDifference, Boolean> func) {
		Map<String, DbObjectDifference> map = CommonUtils.linkedMap();
		list.stream().filter(obj -> func.apply(obj)).forEach(obj -> {
			Object original = obj.getOriginal();
			Object target = obj.getTarget();
			if (original instanceof NameProperty) {
				NameProperty<?> nameProperty = (NameProperty<?>) original;
				map.put(nameProperty.getName(), obj);
			}
			if (target instanceof NameProperty) {
				NameProperty<?> nameProperty = (NameProperty<?>) target;
				map.put(nameProperty.getName(), obj);
			}
		});
		return map;
	}

	@Override
	protected void toString(ToStringBuilder builder) {
		SeparatedStringBuilder sepBuilder = new SeparatedStringBuilder("");
		for (DbObjectDifference diff : list) {
			if (diff.getState().isChanged()) {
				sepBuilder.add(diff);
			}
		}
		builder.add(sepBuilder.toString());
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see java.lang.Comparable#compareTo(java.lang.Object)
	 */
	@Override
	public int compareTo(Difference<?> o) {
		if (o instanceof DbObjectDifference) {
			return 1;
		}
		if (o instanceof DbObjectPropertyDifference) {
			return 1;
		}
		return 0;
	}

	@Override
	public void removeRecursive(BiPredicate<String, Difference<?>> predicate) {
		Set<DbObjectDifference> children = CommonUtils.set();
		for (DbObjectDifference child : this.list) {
			if (predicate.test(null, child)) {
				children.add(child);
			}
		}
		for (DbObjectDifference child : children) {
			this.list.remove(child);
		}
		for (DbObjectDifference child : this.list) {
			if (!child.getState().isChanged()) {
				children.add(child);
			}
		}
		for (DbObjectDifference child : children) {
			this.list.remove(child);
		}
		if (this.list.size() == 0) {
			this.setState(State.Unchanged);
		}
	}

	@Override
	public boolean equals(Object obj) {
		if (!super.equals(obj)) {
			return false;
		}
		if (!(obj instanceof DbObjectDifferenceCollection)) {
			return false;
		}
		DbObjectDifferenceCollection cst = (DbObjectDifferenceCollection) obj;
		if (!this.getList().equals(cst.getList())) {
			return false;
		}
		return true;
	}
}
