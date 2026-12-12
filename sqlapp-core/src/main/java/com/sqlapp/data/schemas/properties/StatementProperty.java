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

package com.sqlapp.data.schemas.properties;

import java.util.Collection;

import com.sqlapp.util.CommonUtils;

/**
 * Definition IF
 * 
 * @author satoh
 *
 */
public interface StatementProperty<T> extends StatementGetter, StatementSetter<T> {

	@SuppressWarnings("unchecked")
	default T addStatement(String... texts) {
		if (this.getStatement() == null) {
			this.setStatement(CommonUtils.list());
		}
		if (texts == null) {
			return (T) this;
		}
		for (String text : texts) {
			this.getStatement().add(text);
		}
		return (T) this;
	}

	@SuppressWarnings("unchecked")
	default T addStatement(Collection<String> texts) {
		if (this.getStatement() == null) {
			this.setStatement(CommonUtils.list());
		}
		if (texts == null) {
			return (T) this;
		}
		for (String text : texts) {
			this.getStatement().add(text);
		}
		return (T) this;
	}

}
