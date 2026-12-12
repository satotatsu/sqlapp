/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-virtica.
 *
 * sqlapp-core-virtica is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-virtica is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-virtica.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package com.sqlapp.elk.util;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

import com.sqlapp.elk.TableSvgCreator;
import com.sqlapp.util.CommonUtils;

/**
 * Multi-line text of an edge label. Empty lines are skipped.
 */
public class SVGTextBuilder {
	/**
	 * Line advance of the second and later lines, relative to the label font size.
	 */
	public static final String LINE_ADVANCE = "1.2em";

	private final List<String> lines;
	private final double maxLength;

	public SVGTextBuilder(String[] args) {
		List<String> list = new ArrayList<>();
		if (args != null) {
			for (String arg : args) {
				if (!CommonUtils.isEmpty(arg)) {
					list.add(arg);
				}
			}
		}
		this.lines = Collections.unmodifiableList(list);
		MaxLengthCalculator calc = new MaxLengthCalculator(0.0, TableSvgCreator.FONT_SIZE);
		for (String line : lines) {
			calc.add(line);
		}
		this.maxLength = calc.calc();
	}

	public double getMaxLength() {
		return maxLength;
	}

	public int getCount() {
		return lines.size();
	}

	public List<String> getLines() {
		return lines;
	}

	/** Plain, unescaped text with one line per label line. */
	public String getText() {
		return String.join("\n", lines);
	}

	/**
	 * Escaped SVG text content. Every following line starts again at {@code x} and
	 * advances by a constant {@link #LINE_ADVANCE}.
	 */
	public String toSvgText(double x) {
		StringBuilder builder = new StringBuilder();
		for (int i = 0; i < lines.size(); i++) {
			String line = EscapeUtils.escapeXml(lines.get(i));
			if (i == 0) {
				builder.append(line);
				continue;
			}
			builder.append(String.format(Locale.ROOT, "<tspan x='%f' dy='%s'>", x, LINE_ADVANCE));
			builder.append(line);
			builder.append("</tspan>");
		}
		return builder.toString();
	}
}
