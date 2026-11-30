package ee.schimke.composeai.uibuilder.cli

import ee.schimke.composeai.uibuilder.desktop.main as desktopMain
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import kotlin.system.exitProcess

internal val USAGE =
  """
  Usage:
    compose-ui-builder [open] [design.uid] [--catalog <id>] [--catalog-file <capabilities.json>]
                       [--template <id>] [--server <url>]
    compose-ui-builder open <project-dir> [server ui options]
    compose-ui-builder self-update [<version>] [--dry-run]
    compose-ui-builder --version | --help

  open with no target, or a .uid design file, starts the desktop editor. Designs with no file are
  kept under ~/.compose-preview/ui-builder-desktop.

  open <project-dir> (a directory with settings.gradle[.kts] or gradlew) builds that project's
  previews and opens the builder against them, so exported code calls your composables. It runs
  `compose-preview-server ui` in the project when that is on PATH, else `compose-render ui-builder`
  (or `compose-preview ui-builder`). Options after the directory, such as --module, go to it.

  self-update re-runs the installer this copy came from (scripts/install.sh).
  """
    .trimIndent()

fun main(args: Array<String>) {
  when (val command = CliCommand.parse(args.toList())) {
    CliCommand.Help -> println(USAGE)
    CliCommand.Version -> println("${SelfUpdate.NAME} ${version()}")
    is CliCommand.SelfUpdate -> exitProcess(selfUpdate(command.args))
    is CliCommand.Open ->
      when (val target = OpenTarget.classify(command.args)) {
        is OpenTarget.Desktop -> desktopMain(target.args.toTypedArray())
        is OpenTarget.Project -> exitProcess(openProject(target))
        is OpenTarget.Invalid -> {
          System.err.println(target.message)
          exitProcess(2)
        }
      }
  }
}

private fun version(): String =
  CliCommand::class.java.`package`?.implementationVersion ?: "development build"

private fun openProject(target: OpenTarget.Project): Int {
  val handoff =
    ProjectHandoff.choose(target, ::onPath)
      ?: run {
        System.err.println(ProjectHandoff.notFoundMessage())
        return 1
      }
  return try {
    ProcessBuilder(handoff.command)
      .directory(handoff.directory.toFile())
      .apply { environment().putAll(handoff.environment) }
      .inheritIO()
      .start()
      .waitFor()
  } catch (e: Exception) {
    System.err.println(
      "compose-ui-builder: could not start ${handoff.command.first()}: ${e.message ?: e}",
    )
    1
  }
}

private fun selfUpdate(args: List<String>): Int {
  val userHome =
    Path.of(System.getenv("HOME")?.takeIf(String::isNotBlank) ?: System.getProperty("user.home"))
  return when (val plan = SelfUpdate.plan(args, appHome(), System::getenv, userHome)) {
    SelfUpdate.Plan.Help -> {
      println(SelfUpdate.USAGE)
      0
    }
    is SelfUpdate.Plan.Invalid -> {
      System.err.println(plan.message)
      2
    }
    is SelfUpdate.Plan.Refuse -> {
      System.err.println(plan.advice)
      if (plan.dryRun) {
        println(SelfUpdate.describe(plan.command))
        0
      } else 1
    }
    is SelfUpdate.Plan.Run ->
      if (plan.dryRun) {
        println(SelfUpdate.describe(plan.command))
        0
      } else {
        System.err.println("==> running: ${SelfUpdate.describe(plan.command)}")
        ProcessBuilder(plan.command).inheritIO().start().waitFor()
      }
  }
}

/** The installed distribution's root: this jar is `<home>/lib/<jar>`. */
private fun appHome(): Path? = runCatching {
  Path.of(CliCommand::class.java.protectionDomain.codeSource.location.toURI())
    .toRealPath()
    .parent
    ?.parent
}
  .getOrNull()

/** The first executable named [name] on `PATH` (with Windows' launcher extensions). */
internal fun onPath(name: String, path: String? = System.getenv("PATH")): Path? {
  val windows = System.getProperty("os.name").orEmpty().startsWith("Windows")
  val names = if (windows) listOf("$name.exe", "$name.bat", "$name.cmd", name) else listOf(name)
  return path
    .orEmpty()
    .split(File.pathSeparator)
    .filter(String::isNotBlank)
    .flatMap { dir -> names.map { Path.of(dir, it) } }
    .firstOrNull { Files.isRegularFile(it) && Files.isExecutable(it) }
    // Absolute before the project handoff changes the child's working directory: a relative
    // PATH entry would otherwise resolve against the project.
    ?.toAbsolutePath()
}
