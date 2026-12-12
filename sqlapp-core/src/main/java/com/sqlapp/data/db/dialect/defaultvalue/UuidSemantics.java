package com.sqlapp.data.db.dialect.defaultvalue;

import java.util.Objects;

/**
 * Semantics of a generated UUID value: how it is generated and how it is
 * stored.
 *
 * @param version   generation method
 * @param form      representation of the value
 * @param uppercase whether hexadecimal digits are upper case; only meaningful
 *                  for {@link Form#TEXT} and {@link Form#HEX}
 */
public record UuidSemantics(Version version, Form form, boolean uppercase) {

	/** How the UUID is generated. */
	public enum Version {
		/** Random (RFC 9562 version 4). */
		RANDOM,
		/** Time and node based (version 1). */
		TIME_BASED,
		/**
		 * Time-ordered, such as version 7 or a version 1 value with swapped time
		 * fields.
		 */
		TIME_ORDERED,
		/**
		 * A product-specific layout, such as Oracle SYS_GUID or SQL Server
		 * NEWSEQUENTIALID.
		 */
		PRODUCT_SPECIFIC
	}

	/** How the UUID value is represented. */
	public enum Form {
		/**
		 * A native UUID type such as PostgreSQL {@code uuid} or SQL Server
		 * {@code uniqueidentifier}.
		 */
		NATIVE,
		/** 36 characters with hyphens. */
		TEXT,
		/** 32 hexadecimal characters without hyphens. */
		HEX,
		/** 16 bytes. */
		BINARY;

		/** Whether the representation has letter case. */
		public boolean hasCase() {
			return this == TEXT || this == HEX;
		}
	}

	public UuidSemantics {
		Objects.requireNonNull(version, "version");
		Objects.requireNonNull(form, "form");
		if (!form.hasCase()) {
			uppercase = false;
		}
	}

	/** Creates semantics without letter case. */
	public static UuidSemantics of(final Version version, final Form form) {
		return new UuidSemantics(version, form, false);
	}

	/** Returns a copy with another representation. */
	public UuidSemantics withForm(final Form form, final boolean uppercase) {
		return new UuidSemantics(version, form, uppercase);
	}

	/** Returns a copy with another generation method. */
	public UuidSemantics withVersion(final Version version) {
		return new UuidSemantics(version, form, uppercase);
	}
}
