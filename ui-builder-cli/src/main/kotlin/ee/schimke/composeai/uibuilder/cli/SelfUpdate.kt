package ee.schimke.composeai.uibuilder.cli

import java.nio.file.Files
import java.nio.file.Path

/**
 * `compose-ui-builder self-update [<version>] [--dry-run]`: installs the newest release (or the
 * given one) the way `scripts/install.sh` first installed it, by running that script again. The
 * same shape as android-simulator's `self-update`.
 *
 * Only an install the script made can update itself: it is the only one this process may replace. A
 * Gradle `installDist` or other copy is told the install command instead. The `.deb`, `.dmg` and
 * `.msi` installers launch the editor directly and never reach this command.
 */
internal object SelfUpdate {
  const val NAME = "compose-ui-builder"
  const val REPO = "yschimke/compose-ui-builder"
  const val INSTALL_URL = "https://raw.githubusercontent.com/$REPO/main/scripts/install.sh"
  const val HOME_ENV = "COMPOSE_UI_BUILDER_HOME"

  val USAGE =
    """
    Usage: compose-ui-builder self-update [<version>] [--dry-run]

    Installs the newest compose-ui-builder release (or <version>) over this one, when this copy was
    installed by scripts/install.sh. --dry-run prints the command instead of running it. The .deb,
    .dmg and .msi desktop installers update by installing a newer package.
    """
      .trimIndent()

  sealed interface Plan {
    data object Help : Plan

    /** Run [command]; with [dryRun], print it instead. */
    data class Run(val command: List<String>, val dryRun: Boolean) : Plan

    /** This copy cannot replace itself; [advice] says what will. */
    data class Refuse(val advice: String, val command: List<String>, val dryRun: Boolean) : Plan

    data class Invalid(val message: String) : Plan
  }

  fun plan(args: List<String>, appHome: Path?, env: (String) -> String?, userHome: Path): Plan {
    if ("--help" in args || "-h" in args) return Plan.Help
    val unknown = args.filter { it.startsWith("-") && it != "--dry-run" }
    val versions = args.filterNot { it.startsWith("-") }
    if (unknown.isNotEmpty() || versions.size > 1) return Plan.Invalid(USAGE)
    val dryRun = "--dry-run" in args
    val command = command(versions.firstOrNull())
    return if (isScriptInstall(appHome, env, userHome)) Plan.Run(command, dryRun)
    else
      Plan.Refuse(
        "$NAME: this copy was not installed by scripts/install.sh, so it cannot replace itself. " +
          "Install the newest release with:\n  curl -fsSL $INSTALL_URL | bash",
        command,
        dryRun,
      )
  }

  fun command(version: String?): List<String> =
    listOf(
      "bash",
      "-c",
      "set -o pipefail; curl -fsSL $INSTALL_URL | bash -s -- ${version.orEmpty()}".trimEnd(),
    )

  /** Where install.sh unpacks releases, read the way the script reads it. */
  fun installRoot(env: (String) -> String?, userHome: Path): Path =
    env(HOME_ENV)?.takeIf(String::isNotBlank)?.let(Path::of)
      ?: (env("XDG_DATA_HOME")?.takeIf(String::isNotBlank)?.let(Path::of)
          ?: userHome.resolve(".local/share"))
        .resolve(NAME)

  /** install.sh lays a version out as `<root>/<version>/bin/compose-ui-builder`. */
  fun isScriptInstall(appHome: Path?, env: (String) -> String?, userHome: Path): Boolean {
    val home = appHome ?: return false
    if (!Files.isRegularFile(home.resolve("bin/$NAME"))) return false
    val parent = home.toAbsolutePath().normalize().parent ?: return false
    val root = installRoot(env, userHome)
    return runCatching { Files.isSameFile(parent, root) }.getOrDefault(false)
  }
}
