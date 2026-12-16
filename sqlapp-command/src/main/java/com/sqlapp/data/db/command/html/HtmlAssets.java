/*
 * Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com>
 * This file is part of sqlapp-command, licensed under the GNU Lesser General
 * Public License, version 3 or later. See the repository LICENSE file.
 */
package com.sqlapp.data.db.command.html;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Copies bundled highlighters and their redistribution notices without network
 * access.
 */
final class HtmlAssets {

	private HtmlAssets() {
	}

	static void copyTo(Path output) throws IOException {
		Set<String> files = new LinkedHashSet<>();
		files.add("assets/NOTICE.txt");
		files.add("assets/SOURCES.sha256");
		// Copy the complete manifest contents so checksums remain independently
		// verifiable.
		for (HighlightMethod candidate : HighlightMethod.values()) {
			files.add(candidate.getCommonPath() + candidate.getVersion() + "/LICENSE");
			files.addAll(java.util.List.of(candidate.getJs()));
			files.addAll(java.util.List.of(candidate.getCss()));
		}
		for (String file : files) {
			try (var input = HtmlAssets.class.getResourceAsStream(file)) {
				if (input == null) {
					throw new IOException("Missing bundled HTML asset: " + file);
				}
				Path target = output.resolve(file);
				Files.createDirectories(target.getParent());
				Files.copy(input, target, StandardCopyOption.REPLACE_EXISTING);
			}
		}
	}
}
