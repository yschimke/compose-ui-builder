package ee.schimke.composeai.buildlogic

import com.gradleup.tapmoc.TapmocExtension
import com.gradleup.tapmoc.configureKotlinCompatibility
import javax.inject.Inject
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.api.model.ObjectFactory
import org.gradle.api.provider.Property
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.getByType
import org.gradle.kotlin.dsl.withType
import org.jetbrains.kotlin.gradle.tasks.KotlinCompilationTask

abstract class ComposeAiMavenPublishingExtension @Inject constructor(objects: ObjectFactory) {
  /**
   * Defaulted from the project path by [publishedArtifactId]; set it only for a module whose
   * coordinate cannot follow the rule, and say why at the call site.
   */
  val artifactId: Property<String> = objects.property(String::class.java)

  val displayName: Property<String> = objects.property(String::class.java)

  val description: Property<String> = objects.property(String::class.java)

  val inceptionYear: Property<String> = objects.property(String::class.java).convention("2026")

  fun coordinates(displayName: String, description: String) {
    this.displayName.set(displayName)
    this.description.set(description)
  }
}

/**
 * Applied by a module that publishes a library. Applying it is what puts the module in the release
 * set: `settings.gradle.kts` derives the set from this plugin id, the BOM constrains each member,
 * and `checkPublishedPomCoordinates` checks each. Nothing lists the published modules anywhere.
 */
class ComposeAiMavenPublishingPlugin : Plugin<Project> {
  override fun apply(project: Project) {
    project.pluginManager.apply("maven-publish")
    project.pluginManager.apply("com.vanniktech.maven.publish")
    project.configureKotlinFloor()

    val extension =
      project.extensions.create(
        "composeAiMavenPublishing",
        ComposeAiMavenPublishingExtension::class.java,
      )

    project.group = "ee.schimke.composeai"
    project.version = project.publishedVersion(project.publishedArtifactId())

    project.afterEvaluate {
      project.configureComposeAiPublication(
        artifactId = extension.artifactId.orNull ?: project.publishedArtifactId(),
        displayName =
          extension.displayName.orNull
            ?: error("composeAiMavenPublishing.coordinates(...) is required in ${project.path}"),
        artifactDescription =
          extension.description.orNull
            ?: error("composeAiMavenPublishing.coordinates(...) is required in ${project.path}"),
        inceptionYear = extension.inceptionYear,
      )
    }
  }
}

/**
 * Builds the module for the Kotlin version in the catalog's `kotlinCoreLibraries`, and fails
 * `check` when a dependency users would see needs a newer one. Apply this convention after the
 * module's Kotlin plugin.
 */
private fun Project.configureKotlinFloor() {
  val floor =
    extensions
      .getByType<VersionCatalogsExtension>()
      .named("libs")
      .findVersion("kotlinCoreLibraries")
      .get()
      .requiredVersion
  pluginManager.apply("com.gradleup.tapmoc")
  configureKotlinCompatibility(version = floor)
  extensions.configure<TapmocExtension> { checkDependencies() }
  // Kotlin warns that the floor's language version is deprecated; targeting it is deliberate.
  tasks.withType<KotlinCompilationTask<*>>().configureEach {
    compilerOptions.freeCompilerArgs.add("-Xsuppress-version-warnings")
  }
}
