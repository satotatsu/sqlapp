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

import java.util.LinkedHashSet;
import java.util.Set;

import com.sqlapp.data.parameter.ParameterDefinition;
import com.sqlapp.data.parameter.ParametersContext;

/**
 * Parameters context that records names the template evaluated but the caller
 * did not supply. Legacy evaluation treats them as null; the facade reports
 * them instead.
 */
final class TrackingParametersContext extends ParametersContext {

	private static final long serialVersionUID = 1L;

	private final Set<String> missing;

	TrackingParametersContext() {
		this(new LinkedHashSet<>());
	}

	private TrackingParametersContext(final Set<String> missing) {
		this.missing = missing;
	}

	@Override
	public Object get(final String key) {
		if (!containsKeyInternal(key) && !isInternalName(key)) {
			missing.add(key);
		}
		return super.get(key);
	}

	private static boolean isInternalName(final String key) {
		return ParameterDefinition.COUNTSQL_KEY_PARANETER_NAME.equals(key)
				|| ParameterDefinition.ROW_KEY_PARANETER_NAME.equals(key)
				|| ParameterDefinition.OFFSET_KEY_PARANETER_NAME.equals(key);
	}

	Set<String> getMissing() {
		return missing;
	}

	/** A copy for a loop body; names missing there are reported here too. */
	@Override
	public TrackingParametersContext clone() {
		final TrackingParametersContext copy = new TrackingParametersContext(missing);
		copy.getInternalMap().putAll(getInternalMap());
		copy.getOperatorMap().putAll(getOperatorMap());
		return copy;
	}
}
