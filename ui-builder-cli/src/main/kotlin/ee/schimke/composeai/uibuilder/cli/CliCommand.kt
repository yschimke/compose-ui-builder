package ee.schimke.composeai.uibuilder.cli

import java.nio.file.Files
import java.nio.file.Path

/** What a `compose-ui-builder` command line asks for. Decided here, run by `Main.kt`. */
internal sealed interface CliCommand {
  data object Help : CliCommand

  data object Version : CliCommand

  /** `open`, or a bare command line: everything after the subcommand. */
  data class Open(val args: List<String>) : CliCommand

  data class SelfUpdate(val args: List<String>) : CliCommand

  /** `import-watch-face`: a Watch Face Format project into a `.uid` design. */
  data class ImportWatchFace(
    val source: Path,
    val output: Path?,
    /** The watch face catalog to pin; null for `wff-watchface`. */
    val catalog: String?,
    val wffVersion: Int?,
    val title: String?,
  ) : CliCommand

  /** A command line that names a command but cannot be run as written. */
  data class Invalid(val message: String) : CliCommand

  companion object {
    fun parse(args: List<String>): CliCommand {
      val first = args.firstOrNull() ?: return Open(emptyList())
      return when (first) {
        "-h",
        "--help",
        "help" -> Help
        "-V",
        "--version",
        "version" -> Version
        "self-update" -> SelfUpdate(args.drop(1))
        "import-watch-face" -> importWatchFace(args.drop(1))
        // Bare `compose-ui-builder [design.uid] [--catalog …]` is `open`.
        else -> {
          val open = if (first == "open") args.drop(1) else args
          if (open.any { it == "-h" || it == "--help" }) Help else Open(open)
        }
      }
    }

    const val IMPORT_USAGE =
      "usage: compose-ui-builder import-watch-face <watchface.xml|project-dir> [-o <design.uid>] " +
        "[--catalog wff-watchface|rc-watchface] [--wff-version <1-5>] [--title <title>]"

    private fun importWatchFace(args: List<String>): CliCommand {
      if (args.any { it == "-h" || it == "--help" }) return Invalid(IMPORT_USAGE)
      var source: Path? = null
      var output: Path? = null
      var catalog: String? = null
      var version: Int? = null
      var title: String? = null
      var i = 0
      fun value(): String? = args.getOrNull(++i)
      while (i < args.size) {
        when (val arg = args[i]) {
          "-o",
          "--output" -> output = value()?.let(Path::of) ?: return Invalid(IMPORT_USAGE)
          "--catalog" ->
            catalog =
              value()?.takeIf { it == "wff-watchface" || it == "rc-watchface" }
                ?: return Invalid(IMPORT_USAGE)
          "--wff-version" ->
            version = value()?.toIntOrNull()?.takeIf { it in 1..5 } ?: return Invalid(IMPORT_USAGE)
          "--title" -> title = value() ?: return Invalid(IMPORT_USAGE)
          else -> {
            if (arg.startsWith("-") || source != null) return Invalid(IMPORT_USAGE)
            source = Path.of(arg)
          }
        }
        i++
      }
      return ImportWatchFace(
        source ?: return Invalid(IMPORT_USAGE),
        output,
        catalog,
        version,
        title,
      )
    }
  }
}

/** What `open`'s arguments name. */
internal sealed interface OpenTarget {
  /** The desktop editor; [args] are `DesktopLaunchOptions`' own, passed through untouched. */
  data class Desktop(val args: List<String>) : OpenTarget

  /** A Gradle project, opened through the preview server with [forwarded] after its command. */
  data class Project(val directory: Path, val forwarded: List<String>) : OpenTarget

  data class Invalid(val message: String) : OpenTarget

  companion object {
    /** The desktop app's flags that take a value, so a value is never read as the target. */
    private val VALUE_FLAGS = setOf("--catalog", "--catalog-file", "--template", "--server")

    /**
     * The first positional argument decides: a Gradle project directory opens project mode, any
     * other directory is a mistake, and anything else (a `.uid` file, or nothing) opens the editor.
     */
    fun classify(args: List<String>, cwd: Path = Path.of("")): OpenTarget {
      val index = firstPositional(args) ?: return Desktop(args)
      val path = cwd.resolve(args[index])
      if (!Files.isDirectory(path)) return Desktop(args)
      if (!isGradleProject(path)) {
        return Invalid(
          "compose-ui-builder: ${args[index]} is a directory but not a Gradle project (no " +
            "settings.gradle[.kts] or gradlew). Open a design with `compose-ui-builder open " +
            "<design.uid>`, or a project with `compose-ui-builder open <project-dir>`.",
        )
      }
      return Project(
        path.toAbsolutePath().normalize(),
        args.filterIndexed { i, _ -> i != index },
      )
    }

    fun isGradleProject(directory: Path): Boolean =
      listOf("settings.gradle.kts", "settings.gradle", "gradlew").any {
        Files.isRegularFile(directory.resolve(it))
      }

    private fun firstPositional(args: List<String>): Int? {
      var i = 0
      while (i < args.size) {
        val arg = args[i]
        when {
          arg in VALUE_FLAGS -> i += 2
          arg.startsWith("-") -> i++
          else -> return i
        }
      }
      return null
    }
  }
}

/**
 * The process that opens a Gradle project: its argv, the extra environment it gets, and the
 * directory it runs in (the project: neither the server's `ui` nor `ui-builder` takes a project
 * flag, both build the project they are started in).
 */
internal data class ProjectHandoff(
  val command: List<String>,
  val directory: Path,
  val environment: Map<String, String> = emptyMap(),
) {
  companion object {
    const val SERVER = "compose-preview-server"
    const val RENDER = "compose-render"
    const val LEGACY = "compose-preview"

    /** The variable the server reads to pick its build host (its `BuildHostDiscovery`). */
    const val BUILD_HOST_ENV = "COMPOSE_PREVIEW_BUILD_HOST"

    const val RENDER_INSTALL =
      "curl -fsSL https://raw.githubusercontent.com/yschimke/compose-ai-tools/main/scripts/install.sh | bash"

    /**
     * Which installed command opens [target], or null when none is on `PATH`.
     *
     * The server's `ui` first: it is what both `ui-builder` launchers exec anyway. It finds its
     * build host as `compose-preview` on `PATH`, so when `compose-render` (the command that
     * replaces `compose-preview`) is installed and nothing chose a host already, it is named
     * explicitly. Without the server, `compose-render ui-builder`, then the deprecated
     * `compose-preview ui-builder`, which provision and exec the server themselves.
     */
    fun choose(
      target: OpenTarget.Project,
      which: (String) -> Path?,
      env: (String) -> String? = System::getenv,
    ): ProjectHandoff? {
      which(SERVER)?.let { server ->
        val chosenHost = "--build-host" in target.forwarded || !env(BUILD_HOST_ENV).isNullOrBlank()
        val render = if (chosenHost) null else which(RENDER)
        return ProjectHandoff(
          listOf(server.toString(), "ui") + target.forwarded,
          target.directory,
          render?.let { mapOf(BUILD_HOST_ENV to it.toString()) } ?: emptyMap(),
        )
      }
      for (launcher in listOf(RENDER, LEGACY)) {
        which(launcher)?.let {
          return ProjectHandoff(
            listOf(it.toString(), "ui-builder") + target.forwarded,
            target.directory,
          )
        }
      }
      return null
    }

    fun notFoundMessage(): String =
      "compose-ui-builder: opening a Gradle project needs $RENDER (or $SERVER) on PATH, and " +
        "neither was found. Install $RENDER with:\n  $RENDER_INSTALL"
  }
}
