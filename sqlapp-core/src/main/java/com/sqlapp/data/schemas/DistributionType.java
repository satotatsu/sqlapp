/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.schemas;

/** Physical layout metadata; SQL support is dialect-specific. */
public enum DistributionType {
	HASH, ROUND_ROBIN, REPLICATED, AUTO, NONE, EXPRESSION
}
