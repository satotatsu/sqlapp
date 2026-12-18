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

/** Transaction state of a write when the client returned or failed. */
public enum TransactionOutcome {
	/** The client owned the transaction and committed it. */
	COMMITTED,
	/**
	 * The caller (or Spring) owns the transaction; executed work is neither
	 * committed nor rolled back by the client.
	 */
	PENDING,
	/** The client owned the transaction and rolled it back. */
	ROLLED_BACK,
	/** The client owned the transaction but nothing was written to commit. */
	NOT_REQUIRED,
	/**
	 * The client owned the transaction but commit or rollback failed, so the
	 * final state is unknown.
	 */
	UNKNOWN
}
