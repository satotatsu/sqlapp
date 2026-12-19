/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.jdbc.spring.boot;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Proxy;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import javax.sql.DataSource;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.sqlapp.jdbc.client.SqlappJdbcClient;

class SqlappJdbcAutoConfigurationTest {

	public record Item(int id, String name) {
	}

	private static final String[] MAPPING = { "sqlapp.jdbc.schema-locations=classpath:example/schema.xml",
			"sqlapp.jdbc.entities=" + Item.class.getName() };

	private final ApplicationContextRunner runner = new ApplicationContextRunner()
			.withConfiguration(AutoConfigurations.of(SqlappJdbcAutoConfiguration.class));

	/** Counts uses as well: a library can swallow the failure. */
	private static final AtomicInteger USES = new AtomicInteger();

	/** Fails when anything connects. */
	private static DataSource unreachable() {
		return (DataSource) Proxy.newProxyInstance(DataSource.class.getClassLoader(), new Class<?>[] { DataSource.class },
				(proxy, method, args) -> switch (method.getName()) {
				case "hashCode" -> System.identityHashCode(proxy);
				case "equals" -> proxy == args[0];
				case "toString" -> "unreachable";
				default -> {
					USES.incrementAndGet();
					throw new IllegalStateException("The client must not use the database at startup: " + method);
				}
				});
	}

	@Configuration
	static class OneDataSource {
		@Bean
		DataSource dataSource() {
			return unreachable();
		}
	}

	@Configuration
	static class TwoDataSources {
		@Bean
		DataSource first() {
			return unreachable();
		}

		@Bean
		DataSource second() {
			return unreachable();
		}
	}

	@Configuration
	static class PrimaryDataSource {
		@Bean
		@Primary
		DataSource first() {
			return unreachable();
		}

		@Bean
		DataSource second() {
			return unreachable();
		}
	}

	@Configuration
	static class OwnClient {
		static final SqlappJdbcClient CLIENT = SqlappJdbcClient.builder(unreachable()).build();

		@Bean
		SqlappJdbcClient myClient() {
			return CLIENT;
		}
	}

	@Test
	void startupNeverUsesTheDatabase() {
		USES.set(0);
		runner.withUserConfiguration(OneDataSource.class).withPropertyValues(MAPPING)
				.run(context -> assertThat(context).hasNotFailed().hasSingleBean(SqlappJdbcClient.class));
		assertThat(USES).hasValue(0);
	}

	@Test
	void backsOff() {
		runner.run(context -> assertThat(context).hasNotFailed().doesNotHaveBean(SqlappJdbcClient.class));
		runner.withUserConfiguration(TwoDataSources.class)
				.run(context -> assertThat(context).hasNotFailed().doesNotHaveBean(SqlappJdbcClient.class));
		runner.withUserConfiguration(PrimaryDataSource.class)
				.run(context -> assertThat(context).hasSingleBean(SqlappJdbcClient.class));
		runner.withUserConfiguration(OneDataSource.class, OwnClient.class)
				.run(context -> assertThat(context).getBean(SqlappJdbcClient.class).isSameAs(OwnClient.CLIENT));
		runner.withUserConfiguration(OneDataSource.class).withPropertyValues("sqlapp.jdbc.enabled=false")
				.run(context -> assertThat(context).doesNotHaveBean(SqlappJdbcClient.class));
	}

	@Test
	void invalidConfigurationFailsAtStartup() {
		final var one = runner.withUserConfiguration(OneDataSource.class);
		one.withPropertyValues("sqlapp.jdbc.schema-locations=classpath:example/missing.xml").run(
				context -> assertThat(context).getFailure().rootCause().hasMessageContaining("example/missing.xml"));
		one.withPropertyValues("sqlapp.jdbc.entities=" + Item.class.getName())
				.run(context -> assertThat(context).getFailure().rootCause().hasMessageContaining("Item"));
	}

	@Configuration
	@EnableAutoConfiguration
	static class Application {
		@Bean
		SqlappJdbcClientCustomizer customizer() {
			return builder -> builder.resourceRoot("example");
		}
	}

	@Test
	void applicationUsesBootTransactions() throws Exception {
		final String url = "jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1";
		final JdbcDataSource setup = new JdbcDataSource();
		setup.setURL(url);
		setup.setUser("sa");
		try (var connection = setup.getConnection(); var statement = connection.createStatement()) {
			statement.execute("CREATE TABLE ITEM(ID INT PRIMARY KEY, NAME VARCHAR(20))");
		}
		final SpringApplication application = new SpringApplication(Application.class);
		application.setWebApplicationType(WebApplicationType.NONE);
		application.setDefaultProperties(Map.of("spring.datasource.url", url, "spring.datasource.username", "sa",
				"sqlapp.jdbc.schema-locations", "classpath:example/schema.xml", "sqlapp.jdbc.entities",
				Item.class.getName()));
		try (var context = application.run()) {
			final SqlappJdbcClient client = context.getBean(SqlappJdbcClient.class);
			final TransactionTemplate transaction = new TransactionTemplate(
					context.getBean(PlatformTransactionManager.class));
			transaction.executeWithoutResult(status -> {
				client.insert(new Item(1, "rolled back"));
				status.setRollbackOnly();
			});
			transaction.executeWithoutResult(status -> client.insert(new Item(2, "kept")));
			assertThat(client.sqlResource("find.sql").param("id", 1).query(Item.class).list()).isEmpty();
			assertThat(client.sqlResource("find.sql").param("id", 2).query(Item.class).single())
					.isEqualTo(new Item(2, "kept"));
		}
	}
}
