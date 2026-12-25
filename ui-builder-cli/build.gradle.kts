/**
 * `:ui-builder-cli` — the `compose-ui-builder` command.
 *
 * A launcher, not a second editor: `compose-ui-builder open [design.uid]` runs
 * `:ui-builder-desktop` in this process, and `compose-ui-builder open <project-dir>` hands a Gradle
 * project to the preview server's `ui` command (or `compose-render ui-builder`), which builds its
 * previews. `self-update` re-runs `scripts/install.sh`.
 *
 * Ships as `compose-ui-builder-<version>.tar.gz` (`distTar`), the archive `scripts/install.sh`
 * installs. One archive for every desktop OS, so it carries Skiko's native runtime for each of
 * them; the `.deb`/`.dmg`/`.msi` installers from `:ui-builder-desktop` stay per-OS and bundle a
 * JVM.
 *
 * Not published to Maven Central and not a seam: nothing compiles against it.
 */
plugins {
  application
  alias(libs.plugins.kotlin.jvm)
  alias(libs.plugins.testballoon)
  alias(libs.plugins.ktfmt)
}

ktfmt { googleStyle() }

// It runs the desktop app's classes in-process, so it launches on their toolchain (21).
kotlin { jvmToolchain(libs.versions.java.ui.builder.get().toInt()) }

// The release tag (`PLUGIN_VERSION`, set by release.yml) or, for any other build, the released
// version as a snapshot. It names the archive and is what `--version` prints.
version =
  providers
    .environmentVariable("PLUGIN_VERSION")
    .orNull
    ?.takeIf(String::isNotBlank)
    ?.removePrefix("v")
    ?: (Regex(""""\.":\s*"([^"]+)"""")
      .find(rootDir.resolve(".release-please-manifest.json").readText())!!
      .groupValues[1] + "-SNAPSHOT")

application {
  applicationName = "compose-ui-builder"
  mainClass.set("ee.schimke.composeai.uibuilder.cli.MainKt")
}

/**
 * Skiko's native runtime for every desktop OS the archive may be unpacked on. `:ui-builder-desktop`
 * brings only the build machine's (`compose.desktop.currentOs`); Skiko loads whichever matches.
 */
val desktopPlatforms = listOf("linux-x64", "linux-arm64", "macos-x64", "macos-arm64", "windows-x64")

dependencies {
  implementation(project(":ui-builder-desktop"))
  implementation(project(":ui-builder-host-jvm"))
  implementation(project(":ui-builder-export"))
  val compose = libs.versions.compose.multiplatform.get()
  desktopPlatforms.forEach { runtimeOnly("org.jetbrains.compose.desktop:desktop-jvm-$it:$compose") }
  testImplementation(kotlin("test"))
}

tasks.named<Jar>("jar") {
  manifest { attributes("Implementation-Version" to project.version.toString()) }
}

distributions {
  main {
    distributionBaseName.set("compose-ui-builder")
    // Both JetBrains Compose Multiplatform and AndroidX Compose publish jars with the same
    // filename (e.g. runtime-saveable-desktop-1.13.0.jar) onto the desktop runtime classpath.
    contents { duplicatesStrategy = DuplicatesStrategy.EXCLUDE }
  }
}

tasks.named<Tar>("distTar") {
  compression = Compression.GZIP
  archiveExtension.set("tar.gz")
}
