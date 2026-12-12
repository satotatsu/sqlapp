/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.schemas.diagnostics;

/**
 * An input that cannot be diagnosed, for example of an unsupported type. It is
 * an execution failure.
 */
public class DdlRiskInputException extends IllegalArgumentException {
	private static final long serialVersionUID = 1L;

	public DdlRiskInputException(final String message) {
		super(message);
	}
}
