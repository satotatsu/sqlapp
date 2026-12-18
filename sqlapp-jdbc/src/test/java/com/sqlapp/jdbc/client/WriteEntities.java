/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-jdbc.
 *
 * sqlapp-jdbc is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-jdbc is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-jdbc.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */


package com.sqlapp.jdbc.client;

/** Entities used by the write tests. */
final class WriteEntities {

	private WriteEntities() {
	}

	/** Mutable bean mapped by convention to employee. */
	public static class Employee {
		private Long id;
		private String code;
		private String name;
		private Integer deptId;
		private String note;

		public Employee() {
		}

		public Employee(final Long id, final String code, final String name, final Integer deptId,
				final String note) {
			this.id = id;
			this.code = code;
			this.name = name;
			this.deptId = deptId;
			this.note = note;
		}

		public Long getId() {
			return id;
		}

		public void setId(final Long id) {
			this.id = id;
		}

		public String getCode() {
			return code;
		}

		public void setCode(final String code) {
			this.code = code;
		}

		public String getName() {
			return name;
		}

		public void setName(final String name) {
			this.name = name;
		}

		public Integer getDeptId() {
			return deptId;
		}

		public void setDeptId(final Integer deptId) {
			this.deptId = deptId;
		}

		public String getNote() {
			return note;
		}

		public void setNote(final String note) {
			this.note = note;
		}
	}

	/** Immutable record of the same table. */
	@DbTable("employee")
	public record EmployeeRecord(@DbId Long id, String code, String name, Integer deptId, String note) {
	}

	/** Partial mapping: note is not mapped. */
	@DbTable("employee")
	public static class EmployeeName {
		public Long id;
		public String code;
		@DbColumn("name")
		public String displayName;
		public Integer deptId;
		@DbTransient
		public String ignored;
	}

	/** Composite primary key. */
	public record OrderLine(int orderId, int lineNo, String item, Integer qty) {
	}
}
