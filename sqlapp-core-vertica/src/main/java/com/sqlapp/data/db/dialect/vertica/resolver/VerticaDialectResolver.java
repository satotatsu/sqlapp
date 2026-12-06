/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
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

package com.sqlapp.data.db.dialect.vertica.resolver;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.resolver.ProductNameDialectResolver;
import com.sqlapp.data.db.dialect.resolver.VersionResolver;
import com.sqlapp.data.db.dialect.vertica.DialectHolder;

public class VerticaDialectResolver extends ProductNameDialectResolver {

	public VerticaDialectResolver() {
		super(".*(vertica|virtica).*", new VerticaVersionResolver());
	}

	/**
	 * Version Resolver
	 * 
	 * @author satoh
	 * 
	 */
	static class VerticaVersionResolver implements VersionResolver {

		/**
		 * serialVersionUID
		 */
		private static final long serialVersionUID = 1L;

		/**
		 * コンストラクタ
		 */
		public VerticaVersionResolver() {
		}

		/*
		 * (non-Javadoc)
		 * 
		 * @see com.sqlapp.data.db.dialect.resolver.VersionResolver#getDialect(int, int,
		 * java.lang.Integer)
		 */
		@Override
		public Dialect getDialect(final int majorVersion, final int minorVersion, final Integer revision) {
			if (majorVersion > 12 || (majorVersion == 12
					&& (minorVersion > 0 || (minorVersion == 0 && revision != null && revision >= 4)))) {
				return DialectHolder.defaultDialect12_0_4;
			} else if (majorVersion > 11 || (majorVersion == 11
					&& (minorVersion > 1 || (minorVersion == 1 && revision != null && revision >= 1)))) {
				return DialectHolder.defaultDialect11_1_1;
			} else if (majorVersion >= 9) {
				return DialectHolder.defaultDialect90;
			} else if (majorVersion >= 8) {
				return DialectHolder.defaultDialect80;
			} else if (majorVersion >= 7) {
				if (minorVersion > 1) {
					return DialectHolder.defaultDialect72;
				} else {
					return DialectHolder.defaultDialect;
				}
			}
			return DialectHolder.defaultDialect;
		}

	}

}
