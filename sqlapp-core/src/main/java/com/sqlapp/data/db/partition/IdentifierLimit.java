package com.sqlapp.data.db.partition;

import java.nio.charset.Charset;
import java.util.Optional;

/**
 * Length limit of identifiers, as found in the database. A limit in characters
 * and a limit in bytes are kept apart; a limit in bytes needs the encoding the
 * database stores names in.
 * <p>
 * When a limit is not known, it is not guessed: {@link #check(String)} returns
 * {@link Result#UNKNOWN}.
 * </p>
 *
 * @param maxCharacters maximum number of characters, or {@code null}
 * @param maxBytes      maximum number of bytes, or {@code null}
 * @param charset       encoding of names, needed with {@code maxBytes}
 */
public record IdentifierLimit(Integer maxCharacters, Integer maxBytes, Charset charset) {

	/** Result of a check. */
	public enum Result {
		FITS, TOO_LONG, UNKNOWN
	}

	public IdentifierLimit {
		if (maxCharacters == null && maxBytes == null) {
			throw new IllegalArgumentException("An identifier limit needs characters or bytes");
		}
	}

	public static IdentifierLimit characters(int maxCharacters) {
		return new IdentifierLimit(maxCharacters, null, null);
	}

	public static IdentifierLimit bytes(int maxBytes, Charset charset) {
		return new IdentifierLimit(null, maxBytes, charset);
	}

	/**
	 * @param name identifier
	 * @return whether the name fits
	 */
	public Result check(String name) {
		if (maxCharacters != null && name.codePointCount(0, name.length()) > maxCharacters) {
			return Result.TOO_LONG;
		}
		if (maxBytes != null) {
			if (charset == null) {
				return Result.UNKNOWN;
			}
			if (name.getBytes(charset).length > maxBytes) {
				return Result.TOO_LONG;
			}
		}
		return Result.FITS;
	}

	/**
	 * @return description of the limit
	 */
	public String describe() {
		return Optional.ofNullable(maxCharacters).map(c -> c + " characters").orElse("")
				+ (maxCharacters != null && maxBytes != null ? ", " : "")
				+ Optional.ofNullable(maxBytes)
						.map(b -> b + " bytes in " + (charset == null ? "an unknown encoding" : charset.name()))
						.orElse("");
	}
}
