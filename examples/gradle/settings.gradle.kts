pluginManagement {
    repositories {
        if (providers.gradleProperty("useLocalSqlapp").orNull == "true") mavenLocal()
        gradlePluginPortal()
    }
    plugins {
        id("com.sqlapp.db") version providers.gradleProperty("sqlappVersion").get()
    }
}

rootProject.name = "sqlapp-gradle-example"
