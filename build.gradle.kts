plugins {
    kotlin("jvm") version "2.3.20"
    application
    `maven-publish`
}

application {
    mainClass = "com.minogin.auth.demo.DemoKt"
}

group = "com.minogin"
version = "0.0.1"

repositories {
    mavenCentral()
}

dependencies {
    // JDBC driver used by the executor + integration tests.
    implementation("org.postgresql:postgresql:42.7.4")

    testImplementation(kotlin("test"))
}

kotlin {
    jvmToolchain(21)
}

java {
    withSourcesJar()
}

tasks.register<JavaExec>("run2") {
    group = "application"
    description = "Runs the conversations playground (Demo2)."
    mainClass = "com.minogin.auth.demo.Demo2Kt"
    classpath = sourceSets["main"].runtimeClasspath
}

tasks.test {
    useJUnitPlatform()

    testLogging {
        events("passed", "skipped", "failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

publishing {
    publications {
        create<MavenPublication>("maven") {
            from(components["java"])
        }
    }
}
