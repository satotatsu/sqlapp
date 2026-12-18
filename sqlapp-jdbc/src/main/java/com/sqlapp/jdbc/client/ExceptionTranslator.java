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

/**
 * Converts client failures before they reach the caller, for example into a
 * framework exception hierarchy. A translation must keep the original failure
 * reachable (as cause or suppressed exception) so its evidence is not lost.
 */
@FunctionalInterface
public interface ExceptionTranslator {

	/** Leaves failures unchanged. */
	ExceptionTranslator NONE = failure -> failure;

	/**
	 * Returns the exception to throw instead of the failure; never null.
	 */
	RuntimeException apply(RuntimeException failure);
}
