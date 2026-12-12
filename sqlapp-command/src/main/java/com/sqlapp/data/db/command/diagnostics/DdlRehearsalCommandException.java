/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.command.diagnostics;

import com.sqlapp.data.diagnostics.FailureKind;
import com.sqlapp.data.schemas.diagnostics.DdlRehearsalResult;
import com.sqlapp.exceptions.CommandException;

/**
 * Failure of {@link RehearseDdlCommand}. {@link FailureKind#POLICY_FAILED} means
 * that the rehearsal completed and the reports were written; the result is
 * available. Every other kind is an execution failure.
 */
public class DdlRehearsalCommandException extends CommandException {
	private static final long serialVersionUID = 1L;

	private final FailureKind failureKind;
	private final transient DdlRehearsalResult result;

	public DdlRehearsalCommandException(final FailureKind failureKind, final String message,
			final DdlRehearsalResult result, final Throwable cause) {
		super(message, cause);
		this.failureKind = failureKind;
		this.result = result;
	}

	public FailureKind getFailureKind() {
		return failureKind;
	}

	/**
	 * @return the result of a completed rehearsal, or {@code null} for an
	 *         execution failure
	 */
	public DdlRehearsalResult getResult() {
		return result;
	}
}
