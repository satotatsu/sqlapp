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

import com.sqlapp.data.interval.IntervalDayToMinute;

/**
 * IntervalDayToMinute配列のコンバーター
 * 
 * @author satoh
 *
 */
public class IntervalDayToMinuteArrayConverter
		extends AbstractArrayConverter<IntervalDayToMinute[], IntervalDayToMinute> {

	/**
	 * serialVersionUID
	 */
	private static final long serialVersionUID = -4019990269964884424L;

	protected IntervalDayToMinuteArrayConverter(Converter<IntervalDayToMinute> unitConverter) {
		super(unitConverter);
	}

	@Override
	protected IntervalDayToMinute[] newArrayInstance(int size) {
		return new IntervalDayToMinute[size];
	}

	@Override
	protected void setArray(IntervalDayToMinute[] array, int i, IntervalDayToMinute value) {
		array[i] = value;
	}

}
