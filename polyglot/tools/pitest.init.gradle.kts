import info.solidsoft.gradle.pitest.PitestPlugin
import info.solidsoft.gradle.pitest.PitestPluginExtension

initscript {
    repositories {
        mavenCentral()
        maven { url = uri("https://plugins.gradle.org/m2/") }
    }
    dependencies {
        classpath("info.solidsoft.gradle.pitest:gradle-pitest-plugin:1.19.0")
    }
}

gradle.beforeProject {
    afterEvaluate {
        pluginManager.apply(PitestPlugin::class.java)
        extensions.configure<PitestPluginExtension>("pitest") {
            targetClasses.set(setOf("mini.prices.Prices", "mini.prices.Prices$*"))
            targetTests.set(setOf("mini.prices.*"))
            pitestVersion.set("1.22.1")
            junit5PluginVersion.set("1.2.3")
            timestampedReports.set(false)
        }
        configurations.matching { it.name.contains("pitest") }.configureEach {
            resolutionStrategy.deactivateDependencyLocking()
        }
    }
}
