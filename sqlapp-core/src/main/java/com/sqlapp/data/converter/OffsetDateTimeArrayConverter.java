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

package com.sqlapp.data.converter;

import java.time.OffsetDateTime;

/**
 * OffsetDateTime Array Converter
 * 
 * @author satoh
 *
 */
public class OffsetDateTimeArrayConverter extends AbstractArrayConverter<OffsetDateTime[], OffsetDateTime> {

	/**
	 * 
	 */
	private static final long serialVersionUID = -5921557202553759609L;

	protected OffsetDateTimeArrayConverter(Converter<OffsetDateTime> unitConverter) {
		super(unitConverter);
	}

	@Override
	protected OffsetDateTime[] newArrayInstance(int size) {
		return new OffsetDateTime[size];
	}

	@Override
	protected void setArray(OffsetDateTime[] array, int i, OffsetDateTime value) {
		array[i] = value;
	}

}
