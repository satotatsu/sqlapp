/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.clickhouse.util;

import java.util.ArrayList;
import java.util.List;

/**
 * Extracts top-level declarations from the server's canonical CREATE TABLE DDL.
 */
public final class ClickHouseDdlParser {
	public record Declaration(String name, String body) {
	}

	private ClickHouseDdlParser() {
	}

	public static List<Declaration> projections(String ddl) {
		List<Declaration> result = new ArrayList<>();
		int open = firstOpen(ddl);
		if (open < 0)
			return result;
		int close = close(ddl, open);
		for (String part : split(ddl.substring(open + 1, close))) {
			String text = part.strip();
			if (!text.matches("(?is)^PROJECTION\\s+.*"))
				continue;
			int start = "PROJECTION".length();
			while (Character.isWhitespace(text.charAt(start)))
				start++;
			int end = identifierEnd(text, start);
			String name = unquote(text.substring(start, end));
			int body = end;
			while (body < text.length() && Character.isWhitespace(text.charAt(body)))
				body++;
			if (body == text.length() || text.charAt(body) != '(')
				throw invalid(text);
			int bodyEnd = close(text, body);
			if (!text.substring(bodyEnd + 1).isBlank())
				throw invalid(text);
			result.add(new Declaration(name, text.substring(body + 1, bodyEnd).strip()));
		}
		return List.copyOf(result);
	}

	private static int firstOpen(String text) {
		for (int i = 0; i < text.length(); i++) {
			char c = text.charAt(i);
			if (c == '\'' || c == '`' || c == '"')
				i = quoteEnd(text, i);
			else if (c == '(')
				return i;
		}
		return -1;
	}

	private static List<String> split(String text) {
		List<String> result = new ArrayList<>();
		int start = 0;
		for (int i = 0; i < text.length(); i++) {
			char c = text.charAt(i);
			if (c == '\'' || c == '`' || c == '"')
				i = quoteEnd(text, i);
			else if (c == '(')
				i = close(text, i);
			else if (c == ',') {
				result.add(text.substring(start, i));
				start = i + 1;
			}
		}
		result.add(text.substring(start));
		return result;
	}

	private static int close(String text, int start) {
		int depth = 1;
		for (int i = start + 1; i < text.length(); i++) {
			char c = text.charAt(i);
			if (c == '\'' || c == '`' || c == '"')
				i = quoteEnd(text, i);
			else if (c == '(')
				depth++;
			else if (c == ')' && --depth == 0)
				return i;
		}
		throw invalid(text);
	}

	private static int identifierEnd(String text, int start) {
		char c = text.charAt(start);
		if (c == '`' || c == '"')
			return quoteEnd(text, start) + 1;
		int end = start;
		while (end < text.length() && !Character.isWhitespace(text.charAt(end)) && text.charAt(end) != '(')
			end++;
		if (start == end)
			throw invalid(text);
		return end;
	}

	private static int quoteEnd(String text, int start) {
		char quote = text.charAt(start);
		for (int i = start + 1; i < text.length(); i++) {
			char c = text.charAt(i);
			if (c == '\\')
				i++;
			else if (c == quote) {
				if (i + 1 < text.length() && text.charAt(i + 1) == quote)
					i++;
				else
					return i;
			}
		}
		throw invalid(text);
	}

	private static String unquote(String name) {
		if (name.startsWith("`") || name.startsWith("\"")) {
			char quote = name.charAt(0);
			return name.substring(1, name.length() - 1).replace("" + quote + quote, "" + quote)
					.replace("\\" + quote, "" + quote).replace("\\\\", "\\");
		}
		return name;
	}

	private static IllegalArgumentException invalid(String ddl) {
		return new IllegalArgumentException("Invalid ClickHouse canonical table/projection DDL: " + ddl);
	}
}
