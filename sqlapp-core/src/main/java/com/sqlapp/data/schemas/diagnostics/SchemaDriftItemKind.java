/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.schemas.diagnostics;

/** How an object of one side relates to the other side. */
public enum SchemaDriftItemKind {
	/** Present on both sides with no difference that a rule reported. */
	MATCHED,
	/** Present on both sides with at least one differing property. */
	DIFFERENT,
	/** Present only in the expected input. */
	MISSING,
	/** Present only in the actual input. */
	EXTRA,
	/** A constraint or index paired across sides by its definition. */
	NAME_DIFFERS
}
