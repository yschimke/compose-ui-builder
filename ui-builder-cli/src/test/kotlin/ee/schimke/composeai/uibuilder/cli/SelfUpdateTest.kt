package ee.schimke.composeai.uibuilder.cli

import de.infix.testBalloon.framework.core.testSuite
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

val SelfUpdateTest by testSuite {
  testFixture {
    object {
      val home: Path = Files.createTempDirectory("compose-ui-builder-home")

      fun cleanUp() = home.toFile().deleteRecursively().let {}
    }
  }
    .closeWith { cleanUp() }
    .asContextForEach {
      test("help prints usage and never updates") {
        assertEquals(SelfUpdate.Plan.Help, SelfUpdate.plan(listOf("--help"), null, noEnv, home))
        assertEquals(
          SelfUpdate.Plan.Help,
          SelfUpdate.plan(listOf("3.161.0", "-h"), null, noEnv, home),
        )
      }

      test("an install script copy re-runs the installer with the version") {
        val app = installed(home.resolve(".local/share/compose-ui-builder"))
        val plan = SelfUpdate.plan(listOf("3.162.0"), app, noEnv, home)
        assertEquals(
          SelfUpdate.Plan.Run(
            listOf(
              "bash",
              "-c",
              "set -o pipefail; curl -fsSL ${SelfUpdate.INSTALL_URL} | bash -s -- \"\$@\"",
              "self-update",
              "3.162.0",
            ),
            dryRun = false,
          ),
          plan,
        )
      }

      test("dry run with no version installs the newest") {
        val app = installed(home.resolve(".local/share/compose-ui-builder"))
        val plan = SelfUpdate.plan(listOf("--dry-run"), app, noEnv, home)
        assertIs<SelfUpdate.Plan.Run>(plan)
        assertTrue(plan.dryRun)
        assertEquals("self-update", plan.command.last())
        assertEquals(
          "curl -fsSL ${SelfUpdate.INSTALL_URL} | bash -s --",
          SelfUpdate.describe(plan.command),
        )
      }

      test("the install root follows COMPOSE_UI_BUILDER_HOME and XDG_DATA_HOME") {
        val custom = home.resolve("custom")
        val app = installed(custom)
        val env = mapOf("COMPOSE_UI_BUILDER_HOME" to custom.toString())
        assertIs<SelfUpdate.Plan.Run>(SelfUpdate.plan(emptyList(), app, env::get, home))

        val xdg = home.resolve("xdg")
        val xdgApp = installed(xdg.resolve("compose-ui-builder"))
        val xdgEnv = mapOf("XDG_DATA_HOME" to xdg.toString())
        assertIs<SelfUpdate.Plan.Run>(SelfUpdate.plan(emptyList(), xdgApp, xdgEnv::get, home))
      }

      test("any other copy is refused with the install command") {
        val buildTree = installed(home.resolve("checkout/ui-builder-cli/build/install"))
        val plan = SelfUpdate.plan(emptyList(), buildTree, noEnv, home)
        assertIs<SelfUpdate.Plan.Refuse>(plan)
        assertTrue(SelfUpdate.INSTALL_URL in plan.advice)
        assertIs<SelfUpdate.Plan.Refuse>(SelfUpdate.plan(emptyList(), null, noEnv, home))
      }

      test("unknown flags and two versions are usage errors") {
        assertIs<SelfUpdate.Plan.Invalid>(SelfUpdate.plan(listOf("--force"), null, noEnv, home))
        assertIs<SelfUpdate.Plan.Invalid>(
          SelfUpdate.plan(listOf("1.0.0", "2.0.0"), null, noEnv, home),
        )
      }

      test("a version that is not a release version never reaches the shell") {
        val app = installed(home.resolve(".local/share/compose-ui-builder"))
        for (bad in listOf("3.161.0\$(touch /tmp/marker)", "3.161.0;id", "latest", "3.161")) {
          assertIs<SelfUpdate.Plan.Invalid>(SelfUpdate.plan(listOf(bad), app, noEnv, home), bad)
        }
        for (good in listOf("3.161.0", "v3.161.0", "3.161.0-rc.1")) {
          assertIs<SelfUpdate.Plan.Run>(SelfUpdate.plan(listOf(good), app, noEnv, home), good)
        }
      }
    }
}

private val noEnv: (String) -> String? = { null }

/** A distribution laid out under [root] as install.sh lays one out. */
private fun installed(root: Path, version: String = "3.161.0"): Path =
  root.resolve(version).also {
    it.resolve("bin").createDirectories().resolve("compose-ui-builder").writeText("")
  }
