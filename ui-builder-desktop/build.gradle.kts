import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
  alias(libs.plugins.ktfmt)
  alias(libs.plugins.kotlin.multiplatform)
  alias(libs.plugins.testballoon)
  alias(libs.plugins.kotlin.serialization)
  alias(libs.plugins.compose.multiplatform)
  alias(libs.plugins.compose.compiler)
}

ktfmt { googleStyle() }

val uiBuilderJava = JavaLanguageVersion.of(libs.versions.java.ui.builder.get().toInt())

kotlin {
  jvmToolchain(uiBuilderJava.asInt())
  jvm()

  sourceSets {
    jvmMain.dependencies {
      // Sessions, catalogs, files and export; this module is the window and the File menu.
      implementation(project(":ui-builder-host-jvm"))
      implementation(libs.compose.material3)
      @Suppress("DEPRECATION") implementation(compose.desktop.currentOs)
      implementation(libs.kotlinx.coroutines.core)
    }
    jvmTest.dependencies { implementation(kotlin("test")) }
  }
}

compose.desktop {
  application {
    mainClass = "ee.schimke.composeai.uibuilder.desktop.MainKt"
    // The classes are compiled for the `java-ui-builder` toolchain, so they have to be launched
    // (by `run`) and bundled (by `packageDeb`) with it. Compose Desktop's default is the JVM
    // running Gradle, which on a JDK 17 daemon fails every `run` with UnsupportedClassVersionError.
    javaHome =
      javaToolchains
        .launcherFor { languageVersion = uiBuilderJava }
        .get()
        .metadata
        .installationPath
        .asFile
        .absolutePath
    nativeDistributions {
      // `packageDistributionForCurrentOS` builds the one format for the machine it runs on, so each
      // release runner (Linux, macOS, Windows) contributes its own. Unsigned: signing and
      // notarization need certificates this repository does not hold yet.
      targetFormats(TargetFormat.Deb, TargetFormat.Dmg, TargetFormat.Msi)
      packageName = "compose-ui-builder-desktop"
      // The release passes its tag. Anything else packages as the last released version, because
      // the platform installers refuse the alternatives: a DMG needs a MAJOR above 0, an MSI takes
      // no pre-release suffix, so neither `0.0.0` nor a `-SNAPSHOT` can be packaged at all.
      packageVersion =
        providers.environmentVariable("UI_BUILDER_DESKTOP_VERSION").orNull
          ?: Regex(""""\.":\s*"([^"]+)"""")
            .find(rootDir.resolve(".release-please-manifest.json").readText())!!
            .groupValues[1]
      description = "Offline visual editor for Compose Multiplatform screens and Wear widgets"
      vendor = "Yuri Schimke"
      macOS { bundleID = "ee.schimke.composeai.uibuilder.desktop" }
      windows {
        menu = true
        shortcut = true
        // Fixed, so a newer MSI upgrades an installed one instead of installing beside it.
        upgradeUuid = "5b8f5f0e-3d0a-4c8e-9a47-7f2d1e6c9b31"
      }
    }
  }
}

// The hosts read catalogs from where they publish; their tests must not reach the network, so
// they read the cutover captures (one delivery commit per catalog) through the same store.
tasks.withType<Test>().configureEach {
  systemProperty(
    "compose.uiBuilder.catalogDir",
    rootProject.file("ui-builder-runtime/src/test/resources/catalog-cutover").absolutePath,
  )
}
