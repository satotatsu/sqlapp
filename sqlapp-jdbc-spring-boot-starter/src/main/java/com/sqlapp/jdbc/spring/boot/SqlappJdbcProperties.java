/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.jdbc.spring.boot;

import java.util.ArrayList;
import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.core.io.Resource;

/**
 * Settings of the auto-configured client. Everything else is set with a
 * {@link SqlappJdbcClientCustomizer} bean.
 */
@ConfigurationProperties("sqlapp.jdbc")
public class SqlappJdbcProperties {

	private List<Resource> schemaLocations = new ArrayList<>();
	private List<Class<?>> entities = new ArrayList<>();
	private String resourceRoot;

	/** Schema XML files that describe the tables of object operations. */
	public List<Resource> getSchemaLocations() {
		return schemaLocations;
	}

	public void setSchemaLocations(final List<Resource> schemaLocations) {
		this.schemaLocations = schemaLocations == null ? new ArrayList<>() : schemaLocations;
	}

	/** Entity types to register; they need {@link #getSchemaLocations()}. */
	public List<Class<?>> getEntities() {
		return entities;
	}

	public void setEntities(final List<Class<?>> entities) {
		this.entities = entities == null ? new ArrayList<>() : entities;
	}

	/** Class path prefix of SQL resource paths, or null. */
	public String getResourceRoot() {
		return resourceRoot;
	}

	public void setResourceRoot(final String resourceRoot) {
		this.resourceRoot = resourceRoot;
	}
}
