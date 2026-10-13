plugins {
    kotlin("jvm") version "2.4.21"
    jacoco
    kotlin("plugin.spring") version "2.4.21"
    id("org.springframework.boot") version "4.1.1"
}
repositories { mavenCentral() }
kotlin { jvmToolchain(21) }
layout.buildDirectory.set(file(providers.gradleProperty("testItBuildDir").getOrElse("build")))
val integrationTest by sourceSets.creating
configurations[integrationTest.implementationConfigurationName].extendsFrom(configurations.testImplementation.get())
configurations[integrationTest.runtimeOnlyConfigurationName].extendsFrom(configurations.testRuntimeOnly.get())
integrationTest.compileClasspath += sourceSets.main.get().output
integrationTest.runtimeClasspath += sourceSets.main.get().output

dependencies {
    implementation(kotlin("reflect"))
    implementation("org.postgresql:postgresql:42.7.8")
    implementation("com.zaxxer:HikariCP:7.0.2")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
    testImplementation("org.junit.jupiter:junit-jupiter:5.13.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    implementation(platform("org.springframework.boot:spring-boot-dependencies:4.1.1"))
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
}
tasks.test { useJUnitPlatform(); finalizedBy(tasks.jacocoTestReport) }
val integrationTestTask = tasks.register<Test>("integrationTest") {
    testClassesDirs = integrationTest.output.classesDirs
    classpath = integrationTest.runtimeClasspath
    useJUnitPlatform()
}
jacoco { toolVersion = "0.8.14" }
tasks.jacocoTestReport {
    dependsOn(tasks.test)
    reports { xml.required.set(true); html.required.set(true) }
}
tasks.register<JacocoReport>("jacocoIntegrationTestReport") {
    dependsOn(integrationTestTask)
    executionData(integrationTestTask)
    sourceSets(sourceSets.main.get())
    reports { xml.required.set(true) }
}
dependencyLocking { lockAllConfigurations() }
