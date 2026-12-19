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

/** How the client executed an object write. */
public enum WriteStrategy {
	/**
	 * One statement for an operation of one input, also when it reads generated
	 * keys.
	 */
	SINGLE_STATEMENT,
	/** JDBC batches of one fixed SQL shape. */
	JDBC_BATCH,
	/**
	 * JDBC batches flushed when the per-row SQL shape changes, keeping input order.
	 */
	DYNAMIC_SHAPE_BATCH,
	/** JDBC batches whose generated keys are read after each batch. */
	JDBC_BATCH_WITH_GENERATED_KEYS,
	/**
	 * One execution per input because generated keys must be read and the dialect
	 * cannot map batched keys to inputs safely.
	 */
	PER_ROW_GENERATED_KEYS
}
