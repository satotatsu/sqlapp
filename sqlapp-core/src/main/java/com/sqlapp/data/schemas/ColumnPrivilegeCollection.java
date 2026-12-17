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

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * ColumnPrivilegeのコレクション
 * <p>
 * Lookup candidates are indexed by schema, table and column; final matching
 * retains {@link ColumnPrivilege#like(Object)} semantics and collection order.
 * Identity and structural changes invalidate the index for lazy rebuilding.
 * 
 */
public final class ColumnPrivilegeCollection extends AbstractDbObjectCollection<ColumnPrivilege>
		implements HasParent<Catalog>, NewElement<ColumnPrivilege, ColumnPrivilegeCollection> {
	/**
	 * serialVersionUID
	 */
	private static final long serialVersionUID = 1L;

	// Rebuild lazily after identity changes, replacement, removal or reordering.
	private transient Map<ColumnIdentity, List<ColumnPrivilege>> lookupIndex;
	private transient int indexedSize;

	private record ColumnIdentity(String schema, String table, String column) {
		ColumnIdentity(ColumnPrivilege privilege) {
			this(privilege.getSchemaName(), privilege.getTableName(), privilege.getColumnName());
		}
	}

	void invalidateLookup() {
		lookupIndex = null;
		indexedSize = 0;
	}

	@Override
	protected void renew() {
		invalidateLookup();
		super.renew();
	}

	@Override
	protected void structureChanged() {
		invalidateLookup();
		super.structureChanged();
	}

	@Override
	public void clear() {
		invalidateLookup();
		super.clear();
	}

	@Override
	public void sort() {
		try {
			super.sort();
		} finally {
			invalidateLookup();
		}
	}

	@Override
	public void sort(Comparator<? super ColumnPrivilege> comparator) {
		try {
			super.sort(comparator);
		} finally {
			invalidateLookup();
		}
	}

	@Override
	public ColumnPrivilege find(ColumnPrivilege privilege) {
		if (privilege == null)
			return null;
		if (lookupIndex == null)
			lookupIndex = new HashMap<>();
		// addAll appends directly to the backing list between duplicate lookups.
		while (indexedSize < size()) {
			var existing = get(indexedSize++);
			lookupIndex.computeIfAbsent(new ColumnIdentity(existing), key -> new ArrayList<>()).add(existing);
		}
		var candidates = lookupIndex.get(new ColumnIdentity(privilege));
		if (candidates != null)
			for (var existing : candidates)
				if (existing.like(privilege))
					return existing;
		return null;
	}

	/**
	 * コンストラクタ
	 */
	protected ColumnPrivilegeCollection() {
	}

	/**
	 * コンストラクタ
	 */
	protected ColumnPrivilegeCollection(Catalog parent) {
		super(parent);
	}

	@Override
	protected Supplier<ColumnPrivilegeCollection> newInstance() {
		return () -> new ColumnPrivilegeCollection();
	}

	@Override
	public ColumnPrivilegeCollection clone() {
		return (ColumnPrivilegeCollection) super.clone();
	}

	@Override
	public boolean equals(Object obj, EqualsHandler equalsHandler) {
		if (!(obj instanceof ColumnPrivilegeCollection)) {
			return false;
		}
		if (!super.equals(obj, equalsHandler)) {
			return false;
		}
		return equalsHandler.equalsResult(this, obj);
	}

	@Override
	public Catalog getParent() {
		return (Catalog) super.getParent();
	}

	@Override
	protected Supplier<ColumnPrivilege> getElementSupplier() {
		return () -> new ColumnPrivilege();
	}

	@Override
	public ColumnPrivilege newElement() {
		return super.newElementInternal();
	}

}
