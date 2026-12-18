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

import static com.sqlapp.util.CommonUtils.eqIgnoreCase;
import static com.sqlapp.util.CommonUtils.list;

import java.util.Collection;
import java.util.Iterator;
import java.util.List;
import java.util.ListIterator;
import java.util.function.Consumer;
import java.util.function.Supplier;

import com.sqlapp.data.schemas.properties.SchemaNameGetter;
import com.sqlapp.data.schemas.properties.TableNameGetter;
import com.sqlapp.util.SeparatedStringBuilder;

/**
 * カラムの参照を保持するオブジェクトのコレクション
 * 
 * @author satoh
 * 
 */
public final class ReferenceColumnCollection extends AbstractNamedObjectCollection<ReferenceColumn>
		implements UnOrdered, SchemaNameGetter, TableNameGetter, HasParent<AbstractDbObject<?>>,
		NewElement<ReferenceColumn, ReferenceColumnCollection> {

	/** ReferenceColumn */
	private static final long serialVersionUID = 8912043724651049178L;

	/**
	 * コンストラクタ
	 */
	protected ReferenceColumnCollection() {
	}

	/**
	 * コンストラクタ
	 */
	protected ReferenceColumnCollection(final AbstractDbObject<?> parent) {
		super(parent);
	}

	@Override
	protected Supplier<ReferenceColumnCollection> newInstance() {
		return () -> new ReferenceColumnCollection();
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see java.util.AbstractList#iterator()
	 */
	@Override
	public Iterator<ReferenceColumn> iterator() {
		super.renew();
		return super.iterator();
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see java.util.AbstractList#listIterator()
	 */
	@Override
	public ListIterator<ReferenceColumn> listIterator() {
		super.renew();
		return super.listIterator();
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see com.sqlapp.dataset.AbstractNamedObjectList#get(java.lang.String)
	 */
	@Override
	public ReferenceColumn get(final String name) {
		final ReferenceColumn column = super.get(name);
		if (column != null) {
			if (eqIgnoreCase(name, column.getName())) {
				return column;
			}
		}
		super.renew();
		return super.get(name);
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see com.sqlapp.dataset.AbstractNamedObjectList#get(java.lang.String[])
	 */
	@Override
	public List<ReferenceColumn> getAll(final String... names) {
		super.renew();
		return super.getAll(names);
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see com.sqlapp.dataset.AbstractNamedObjectList#get(java.util.List)
	 */
	@Override
	public List<ReferenceColumn> getAll(final List<String> names) {
		super.renew();
		return super.getAll(names);
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see com.sqlapp.dataset.AbstractNamedObjectList#get(java.util.Collection)
	 */
	@Override
	public List<ReferenceColumn> getAll(final Collection<String> names) {
		super.renew();
		return super.getAll(names);
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see com.sqlapp.dataset.AbstractNamedObjectList#equals(java.lang.Object)
	 */
	@Override
	protected boolean equalsElements(final AbstractNamedObjectCollection<ReferenceColumn> other,
			final EqualsHandler handler) {
		if (!(getParent() instanceof OrderedReferenceColumns)
				&& !(other.getParent() instanceof OrderedReferenceColumns))
			return super.equalsElements(other, handler);
		if (size() != other.size())
			return super.equalsElements(other, handler);
		for (int i = 0; i < size(); i++) {
			if (!equalsElement(get(i), other.get(i), handler))
				return false;
		}
		return true;
	}

	@Override
	public boolean equals(final Object obj, final EqualsHandler equalsHandler) {
		if (!(obj instanceof ReferenceColumnCollection)) {
			return false;
		}
		if (!super.equals(obj, equalsHandler)) {
			return false;
		}
		return equalsHandler.equalsResult(this, obj);
	}

	/**
	 * 指定したカラムを追加します
	 * 
	 * @param name
	 */
	public ReferenceColumn add(final String name) {
		return add(name, col -> {
		});
	}

	/**
	 * Adds a key element that is an SQL expression, not a column, such as
	 * {@code date_trunc('month', created)} in a partition key.
	 *
	 * @param expression SQL expression
	 * @return the element
	 */
	public ReferenceColumn addExpression(final String expression) {
		final ReferenceColumn element = new ReferenceColumn().setExpression(expression);
		if (element.getExpression() == null) {
			throw new IllegalArgumentException("An expression element needs an expression");
		}
		add(element);
		return element;
	}

	/**
	 * Keeps every element of a partition key, and every expression element, at
	 * its own position: a key may use the same column or the same expression
	 * twice, such as {@code RANGE (a, a)} or
	 * {@code RANGE (date_trunc('month', created), date_trunc('month', created))}
	 * on PostgreSQL, so an element equal to an earlier one is added rather than
	 * merged into the first.
	 */
	@Override
	protected boolean addSimple(final ReferenceColumn e) {
		if (keepsEachPosition(e)) {
			return addExpressionElement(size(), e);
		}
		return super.addSimple(e);
	}

	@Override
	void addSimple(final int index, final ReferenceColumn e) {
		if (keepsEachPosition(e)) {
			addExpressionElement(index, e);
			return;
		}
		super.addSimple(index, e);
	}

	private boolean keepsEachPosition(final ReferenceColumn e) {
		return e.isExpression() || getParent() instanceof Partitioning;
	}

	private boolean addExpressionElement(final int index, final ReferenceColumn e) {
		this.inner.add(index, e);
		getNameMap().put(e.getName(), e);
		getSpecificNameMap().put(e.getSpecificName(), e);
		setElementParent(e);
		return true;
	}

	/**
	 * 指定したカラムを追加します
	 * 
	 * @param name
	 */
	public ReferenceColumn add(final String name, final Consumer<ReferenceColumn> cons) {
		if (getTable() != null) {
			final Column column = getTable().getColumns().get(name);
			if (column != null) {
				final ReferenceColumn rColumn = new ReferenceColumn(column);
				super.add(rColumn);
				cons.accept(rColumn);
				return rColumn;
			}
		}
		final ReferenceColumn rColumn = new ReferenceColumn(name);
		super.add(rColumn);
		validate();
		cons.accept(rColumn);
		return rColumn;
	}

	/**
	 * 指定したカラムを追加します
	 * 
	 * @param column
	 */
	public ReferenceColumn add(final Column column) {
		if (getTable() != null) {
			final Column orgColumn = getTable().getColumns().get(column.getName());
			if (orgColumn != null) {
				final ReferenceColumn rColumn = new ReferenceColumn(orgColumn);
				super.add(rColumn);
				return rColumn;
			}
		}
		final ReferenceColumn rColumn = new ReferenceColumn(column);
		super.add(rColumn);
		validate();
		return rColumn;
	}

	/**
	 * 指定したカラムを追加します
	 * 
	 * @param columns
	 */
	public void addAll(final Column... columns) {
		for (final Column column : columns) {
			super.add(new ReferenceColumn(column));
		}
		validate();
	}

	/**
	 * 指定したカラム、Orderを追加します
	 * 
	 * @param name
	 * @param order
	 */
	public ReferenceColumn add(final String name, final Order order) {
		final ReferenceColumn rColumn = add(name);
		rColumn.setOrder(order);
		return rColumn;
	}

	/**
	 * 指定したカラム、nullsOrderを追加します
	 * 
	 * @param name
	 * @param nullsOrder
	 */
	public ReferenceColumn add(final String name, final NullsOrder nullsOrder) {
		final ReferenceColumn rColumn = add(name);
		rColumn.setNullsOrder(nullsOrder);
		return rColumn;
	}

	/**
	 * 指定したカラム、Orderを追加します
	 * 
	 * @param column
	 * @param order
	 */
	public ReferenceColumn add(final Column column, final Order order) {
		final ReferenceColumn rColumn = add(column);
		rColumn.setOrder(order);
		return rColumn;
	}

	/**
	 * 指定したカラム、nullsOrderを追加します
	 * 
	 * @param column
	 * @param nullsOrder
	 */
	public ReferenceColumn add(final Column column, final NullsOrder nullsOrder) {
		final ReferenceColumn rColumn = add(column);
		rColumn.setNullsOrder(nullsOrder);
		return rColumn;
	}

	/**
	 * 指定したカラム、Orderを追加します
	 * 
	 * @param column
	 * @param includedColumn
	 */
	public ReferenceColumn add(final Column column, final boolean includedColumn) {
		final ReferenceColumn rColumn = add(column);
		rColumn.setIncludedColumn(includedColumn);
		return rColumn;
	}

	/**
	 * 指定したカラム(複数)の追加
	 * 
	 * @param names
	 */
	public ReferenceColumnCollection add(final String... names) {
		final int size = names.length;
		for (int i = 0; i < size; i++) {
			add(names[i]);
		}
		return this;
	}

	/**
	 * 一括追加
	 * 
	 * @param c
	 */
	public void addAll(final List<String> c) {
		for (final String str : c) {
			add(str);
		}
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see com.sqlapp.dataset.AbstractNamedObjectList#remove(java.lang.String)
	 */
	@Override
	public boolean remove(final String o) {
		renew();
		final boolean bool = super.remove(o);
		validate();
		return bool;
	}

	public Table getTable() {
		String schemaName = null;
		String tableName = null;
		Table obj = null;
		for (final ReferenceColumn refColumn : this) {
			if (refColumn.getColumn() != null) {
				obj = refColumn.getColumn().getTable();
			}
			if (obj != null) {
				return obj;
			}
			if (refColumn.getSchemaName() != null) {
				schemaName = refColumn.getTableName();
			}
			if (refColumn.getTableName() != null) {
				tableName = refColumn.getTableName();
				break;
			}
		}
		Schema schema = null;
		if (schemaName == null) {
			schema = this.getAncestor(Schema.class);
		} else {
			final SchemaCollection schemas = this.getAncestor(SchemaCollection.class);
			if (schemas != null) {
				schema = schemas.get(schemaName);
			}
		}
		if (schema == null) {
			obj = this.getAncestor(Table.class);
		} else {
			obj = schema.getTable(tableName);
		}
		return obj;
	}

	/**
	 * @return the index
	 */
	public Index getIndex() {
		return this.getAncestor(Index.class);
	}

	@Override
	public AbstractDbObject<?> getParent() {
		return (AbstractDbObject<?>) super.getParent();
	}

	/**
	 * @param parent the parent to set
	 */
	protected ReferenceColumnCollection setParent(final AbstractSchemaObject<?> parent) {
		super.setParent(parent);
		if (parent instanceof Table) {
			setTable((Table) parent);
		}
		return instance();
	}

	private ReferenceColumnCollection instance() {
		return this;
	}

	/**
	 * @param table the table to set
	 */
	protected ReferenceColumnCollection setTable(final Table table) {
		if (table == null) {
			return instance();
		}
		final int size = this.size();
		for (int i = 0; i < size; i++) {
			final ReferenceColumn rColumn = this.get(i);
			rColumn.setTableName(null);
			final Column column = table.getColumns().get(rColumn.getName());
			if (column != null) {
				rColumn.setColumn(column);
			}
		}
		return this;
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see com.sqlapp.dataset.AbstractNamedObjectList#clone()
	 */
	@Override
	public ReferenceColumnCollection clone() {
		return (ReferenceColumnCollection) super.clone();
	}

	public List<Column> toColumns() {
		final List<Column> list = list(this.size());
		for (final ReferenceColumn rCol : this) {
			list.add(rCol.getColumn());
		}
		return list;
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see com.sqlapp.data.schemas.AbstractNamedObjectList#sort()
	 */
	@Override
	public void sort() {
	}

	/**
	 * カラムの文字列表現を取得します
	 * 
	 */
	@Override
	public String toStringSimple() {
		final SeparatedStringBuilder sep = new SeparatedStringBuilder(", ");
		sep.setStart("(").setEnd(")");
		for (final ReferenceColumn column : this) {
			final StringBuilder builder = new StringBuilder(column.getName());
			if (column.getOrder() != null) {
				if (Order.Asc != column.getOrder()) {
					builder.append(" ");
					builder.append(column.getOrder());
				}
				if (column.getNullsOrder() != null) {
					builder.append(" ");
					builder.append(column.getNullsOrder());
				}
				if (column.isIncludedColumn()) {
					builder.append(" included");
				}
			}
			sep.add(builder.toString());
		}
		return sep.toString();
	}

	@Override
	protected ReferenceColumnCollectionXmlReaderHandler getDbObjectXmlReaderHandler() {
		return new ReferenceColumnCollectionXmlReaderHandler();
	}

	@Override
	public String getTableName() {
		final Table table = this.getTable();
		if (table != null) {
			return table.getName();
		}
		return null;
	}

	@Override
	public String getSchemaName() {
		final Table table = this.getTable();
		if (table != null) {
			return table.getSchemaName();
		}
		return null;
	}

	@Override
	protected void validate() {
		super.validate();
	}

	@Override
	public ReferenceColumn newElement() {
		return super.newElementInternal();
	}

	@Override
	protected Supplier<ReferenceColumn> getElementSupplier() {
		return () -> new ReferenceColumn();
	}
}
