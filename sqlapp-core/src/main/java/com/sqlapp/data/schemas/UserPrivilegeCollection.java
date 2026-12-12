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

import java.util.function.Supplier;
import java.util.Collection;
import java.util.ArrayList;

/**
 * UserPrivilegeのコレクション
 * 
 */
public final class UserPrivilegeCollection extends AbstractDbObjectCollection<UserPrivilege>
		implements HasParent<Catalog>, NewElement<UserPrivilege, UserPrivilegeCollection> {
	/**
	 * serialVersionUID
	 */
	private static final long serialVersionUID = 1L;

	/**
	 * コンストラクタ
	 */
	protected UserPrivilegeCollection() {
	}

	/**
	 * コンストラクタ
	 */
	protected UserPrivilegeCollection(Catalog catalog) {
		super(catalog);
	}

	@Override
	protected Supplier<UserPrivilegeCollection> newInstance() {
		return () -> new UserPrivilegeCollection();
	}

	@Override
	public UserPrivilegeCollection clone() {
		return (UserPrivilegeCollection) super.clone();
	}

	/**
	 * Preserve grants with distinct grantors or supplemental principal identities.
	 */
	@Override
	public boolean addAll(Collection<? extends UserPrivilege> privileges) {
		boolean changed = false;
		for (UserPrivilege privilege : new ArrayList<>(privileges)) {
			changed |= add(privilege);
		}
		return changed;
	}

	@Override
	public boolean addAll(int index, Collection<? extends UserPrivilege> privileges) {
		if (index < 0 || index > size())
			throw new IndexOutOfBoundsException(index);
		int cursor = index;
		for (UserPrivilege privilege : new ArrayList<>(privileges)) {
			int before = size();
			add(cursor, privilege);
			if (size() > before)
				cursor++;
		}
		return cursor != index;
	}

	@Override
	public boolean equals(Object obj, EqualsHandler equalsHandler) {
		if (!(obj instanceof UserPrivilegeCollection)) {
			return false;
		}
		if (!super.equals(obj, equalsHandler)) {
			return false;
		}
		return equalsHandler.equalsResult(this, obj);
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see com.sqlapp.data.schemas.Parent#getParent()
	 */
	@Override
	public Catalog getParent() {
		return (Catalog) super.getParent();
	}

	@Override
	public UserPrivilege newElement() {
		return super.newElementInternal();
	}

	@Override
	protected Supplier<UserPrivilege> getElementSupplier() {
		return () -> new UserPrivilege();
	}
}
