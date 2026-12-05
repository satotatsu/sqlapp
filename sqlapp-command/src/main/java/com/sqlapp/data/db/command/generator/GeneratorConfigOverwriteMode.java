/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-command.
 *
 * sqlapp-command is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-command is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-command.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package com.sqlapp.data.db.command.generator;

/**
 * What GenerateDataConfigCommand does when a configuration file already exists.
 */
public enum GeneratorConfigOverwriteMode {
	/** Replace the existing file (default). */
	OVERWRITE,
	/** Keep the existing file and use it as is. */
	SKIP,
	/** Copy the existing file to {@code <name>.<timestamp>.bak} and replace it. */
	BACKUP,
	/** Stop with an error. */
	FAIL;

	public static GeneratorConfigOverwriteMode parse(String value) {
		if (value == null || value.isBlank()) {
			return OVERWRITE;
		}
		for (GeneratorConfigOverwriteMode mode : values()) {
			if (mode.name().equalsIgnoreCase(value.trim())) {
				return mode;
			}
		}
		throw new IllegalArgumentException(
				"Unknown overwriteMode: " + value + ". Expected OVERWRITE, SKIP, BACKUP or FAIL");
	}
}
