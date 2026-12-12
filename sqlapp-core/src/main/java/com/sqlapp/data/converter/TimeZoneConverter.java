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

import static com.sqlapp.util.CommonUtils.isEmpty;

import java.time.Clock;
import java.time.DateTimeException;
import java.time.ZoneId;
import java.util.TimeZone;

/**
 * TimeZoneType Converter
 * 
 * @author SATOH
 *
 */
public class TimeZoneConverter extends AbstractConverter<TimeZone> {

	/**
	 * serialVersionUID
	 */
	private static final long serialVersionUID = 6136157088033787646L;

	@Override
	public TimeZone convertObject(Object value) {
		if (isSupplier(value)) {
			return convertObject(getSupplierValue(value));
		} else if (isEmpty(value)) {
			return getDefaultValue();
		} else if (value instanceof TimeZone) {
			return (TimeZone) value;
		} else if (value instanceof ZoneId) {
			return TimeZone.getTimeZone((ZoneId) value);
		} else if (value instanceof Clock) {
			return TimeZone.getTimeZone(((Clock) value).getZone());
		}
		return toTimeZone(value.toString().trim());
	}

	/**
	 * TimeZone.getTimeZone returns GMT for an unknown ID, which would silently
	 * change the data. IDs and offsets that ZoneId understands ("+09:00", "UTC+9")
	 * are accepted; anything else is an error.
	 */
	private static TimeZone toTimeZone(final String id) {
		final TimeZone timeZone = TimeZone.getTimeZone(id);
		if (!"GMT".equals(timeZone.getID()) || "GMT".equalsIgnoreCase(id)) {
			return timeZone;
		}
		try {
			return TimeZone.getTimeZone(ZoneId.of(id));
		} catch (final DateTimeException e) {
			throw new ConverterException("Unknown time zone: " + id, e);
		}
	}

	@Override
	public String format(TimeZone value) {
		if (value == null) {
			return null;
		}
		return value.getID();
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see java.lang.Object#equals(java.lang.Object)
	 */
	@Override
	public boolean equals(Object obj) {
		if (obj == this) {
			return true;
		}
		if (!super.equals(obj)) {
			return false;
		}
		if (!(obj instanceof TimeZoneConverter)) {
			return false;
		}
		return true;
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see com.sqlapp.data.converter.Converter#copy(java.lang.Object)
	 */
	public TimeZone copy(Object obj) {
		if (obj == null) {
			return null;
		}
		return (TimeZone) convertObject(obj);
	}
}
