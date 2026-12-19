package ee.schimke.composeai.uibuilder.cli

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CliCommandTest {
  private val root: Path = Files.createTempDirectory("compose-ui-builder-cli")

  @AfterTest fun cleanUp() = root.toFile().deleteRecursively().let {}

  private fun project(name: String = "app", marker: String = "settings.gradle.kts"): Path =
    root.resolve(name).createDirectories().also { it.resolve(marker).writeText("") }

  @Test
  fun `no arguments opens the editor`() {
    assertEquals(CliCommand.Open(emptyList()), CliCommand.parse(emptyList()))
  }

  @Test
  fun `bare arguments are open's arguments`() {
    assertEquals(
      CliCommand.Open(listOf("--catalog", "wear-m3", "a.uid")),
      CliCommand.parse(listOf("--catalog", "wear-m3", "a.uid")),
    )
    assertEquals(CliCommand.Open(listOf("a.uid")), CliCommand.parse(listOf("open", "a.uid")))
  }

  @Test
  fun `help and version never open anything`() {
    listOf("--help", "-h", "help").forEach {
      assertEquals(CliCommand.Help, CliCommand.parse(listOf(it)))
    }
    assertEquals(CliCommand.Help, CliCommand.parse(listOf("open", "--help")))
    assertEquals(CliCommand.Help, CliCommand.parse(listOf("a.uid", "-h")))
    listOf("--version", "-V", "version").forEach {
      assertEquals(CliCommand.Version, CliCommand.parse(listOf(it)))
    }
  }

  @Test
  fun `self-update keeps its own arguments, help included`() {
    assertEquals(
      CliCommand.SelfUpdate(listOf("3.161.0", "--dry-run")),
      CliCommand.parse(listOf("self-update", "3.161.0", "--dry-run")),
    )
    assertEquals(
      CliCommand.SelfUpdate(listOf("--help")),
      CliCommand.parse(listOf("self-update", "--help")),
    )
  }

  @Test
  fun `no target or a design file opens the desktop editor with the arguments untouched`() {
    assertEquals(OpenTarget.Desktop(emptyList()), OpenTarget.classify(emptyList(), root))
    val args = listOf("--catalog", "remote-m3", "--template", "weather", "design.uid")
    assertEquals(OpenTarget.Desktop(args), OpenTarget.classify(args, root))
  }

  @Test
  fun `a flag value is never read as the target`() {
    project("m3")
    // `m3` is a project directory here, but it is `--catalog`'s value.
    val args = listOf("--catalog", "m3")
    assertEquals(OpenTarget.Desktop(args), OpenTarget.classify(args, root))
  }

  @Test
  fun `a gradle project directory opens project mode with the rest forwarded`() {
    val dir = project()
    val target = OpenTarget.classify(listOf("app", "--module", "feature"), root)
    assertEquals(
      OpenTarget.Project(dir.toAbsolutePath().normalize(), listOf("--module", "feature")),
      target,
    )
  }

  @Test
  fun `settings gradle and gradlew mark a project too`() {
    assertIs<OpenTarget.Project>(
      OpenTarget.classify(listOf(project("a", "settings.gradle").toString())),
    )
    assertIs<OpenTarget.Project>(OpenTarget.classify(listOf(project("b", "gradlew").toString())))
  }

  @Test
  fun `a directory that is not a project is refused`() {
    root.resolve("docs").createDirectories()
    val target = OpenTarget.classify(listOf("docs"), root)
    assertIs<OpenTarget.Invalid>(target)
    assertTrue("not a Gradle project" in target.message)
  }

  private val projectTarget = OpenTarget.Project(Path.of("/work/app"), listOf("--module", "app"))

  private fun which(vararg present: String): (String) -> Path? = { name ->
    if (name in present) Path.of("/bin", name) else null
  }

  @Test
  fun `the server's ui command is preferred, run in the project`() {
    val handoff =
      ProjectHandoff.choose(
        projectTarget,
        which("compose-preview-server", "compose-preview"),
        { null },
      )
    assertEquals(
      ProjectHandoff(
        listOf("/bin/compose-preview-server", "ui", "--module", "app"),
        Path.of("/work/app"),
      ),
      handoff,
    )
  }

  @Test
  fun `the server is pointed at compose-render as its build host`() {
    val handoff =
      ProjectHandoff.choose(
        projectTarget,
        which("compose-preview-server", "compose-render"),
        { null },
      )
    assertEquals(mapOf("COMPOSE_PREVIEW_BUILD_HOST" to "/bin/compose-render"), handoff?.environment)
  }

  @Test
  fun `a build host already chosen is left alone`() {
    val fromEnv =
      ProjectHandoff.choose(
        projectTarget,
        which("compose-preview-server", "compose-render"),
        { if (it == "COMPOSE_PREVIEW_BUILD_HOST") "/opt/host" else null },
      )
    assertEquals(emptyMap(), fromEnv?.environment)
    val fromFlag =
      ProjectHandoff.choose(
        projectTarget.copy(forwarded = listOf("--build-host", "/opt/host")),
        which("compose-preview-server", "compose-render"),
        { null },
      )
    assertEquals(emptyMap(), fromFlag?.environment)
  }

  @Test
  fun `without the server compose-render then compose-preview launch it`() {
    assertEquals(
      listOf("/bin/compose-render", "ui-builder", "--module", "app"),
      ProjectHandoff.choose(projectTarget, which("compose-render", "compose-preview"), { null })
        ?.command,
    )
    assertEquals(
      listOf("/bin/compose-preview", "ui-builder", "--module", "app"),
      ProjectHandoff.choose(projectTarget, which("compose-preview"), { null })?.command,
    )
  }

  @Test
  fun `nothing on PATH is null, and the message names the compose-render installer`() {
    assertNull(ProjectHandoff.choose(projectTarget, which(), { null }))
    assertTrue(ProjectHandoff.RENDER_INSTALL in ProjectHandoff.notFoundMessage())
  }

  @Test
  fun `PATH lookup finds only executables`() {
    val bin = root.resolve("bin").createDirectories()
    bin.resolve("compose-render").writeText("#!/bin/sh\n")
    assertNull(onPath("compose-render", bin.toString()))
    bin.resolve("compose-render").toFile().setExecutable(true)
    assertEquals(bin.resolve("compose-render"), onPath("compose-render", bin.toString()))
    assertNull(onPath("compose-preview-server", bin.toString()))
  }

  @Test
  fun `a match from a relative PATH entry comes back absolute`() {
    val bin = root.resolve("bin").createDirectories()
    bin.resolve("compose-render").writeText("#!/bin/sh\n")
    bin.resolve("compose-render").toFile().setExecutable(true)
    val relative = Path.of("").toAbsolutePath().relativize(bin.toAbsolutePath())
    assertTrue(!relative.isAbsolute)
    val found = onPath("compose-render", relative.toString())!!
    assertTrue(found.isAbsolute, found.toString())
    assertEquals(bin.resolve("compose-render").toAbsolutePath().normalize(), found.normalize())
  }

  @Test
  fun `import-watch-face takes a source, an output and a watch face catalog`() {
    assertEquals(
      CliCommand.ImportWatchFace(Path.of("face"), null, null, null, null),
      CliCommand.parse(listOf("import-watch-face", "face")),
    )
    assertEquals(
      CliCommand.ImportWatchFace(Path.of("w.xml"), Path.of("o.uid"), "rc-watchface", 2, "T"),
      CliCommand.parse(
        listOf(
          "import-watch-face",
          "--catalog",
          "rc-watchface",
          "w.xml",
          "-o",
          "o.uid",
          "--wff-version",
          "2",
          "--title",
          "T",
        ),
      ),
    )
  }

  @Test
  fun `import-watch-face without a source, or with a bad option, is a usage error`() {
    for (args in
      listOf(
        listOf("import-watch-face"),
        listOf("import-watch-face", "f", "--wff-version", "9"),
        listOf("import-watch-face", "f", "--catalog", "m3-catalog"),
        listOf("import-watch-face", "f", "g"),
        listOf("import-watch-face", "--help"),
      )) {
      assertIs<CliCommand.Invalid>(CliCommand.parse(args), args.toString())
    }
  }
}
