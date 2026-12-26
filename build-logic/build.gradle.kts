plugins {
  `kotlin-dsl`
  id("de.infix.testBalloon") version libs.versions.testballoon.get()
}

// `java-server`, the floor everything a consumer resolves compiles at. Convention plugins run in
// the Gradle JVM, which this build already requires to be that floor.
kotlin { jvmToolchain(libs.versions.java.server.get().toInt()) }

dependencies {
  // The root build puts the Kotlin plugin on the class path these conventions run with.
  compileOnly("org.jetbrains.kotlin:kotlin-gradle-plugin:${libs.versions.kotlin.get()}")
  implementation("com.gradleup.tapmoc:tapmoc-gradle-plugin:${libs.versions.tapmoc.get()}")
  implementation("com.vanniktech:gradle-maven-publish-plugin:${libs.versions.maven.publish.get()}")
  testImplementation(kotlin("test"))
  testImplementation(libs.testballoon.framework.core)
}

tasks.test { useJUnitPlatform() }

gradlePlugin {
  plugins {
    register("composeAiMavenPublishing") {
      id = "composeai.maven-publishing"
      implementationClass = "ee.schimke.composeai.buildlogic.ComposeAiMavenPublishingPlugin"
    }
    register("composeAiBuildTasks") {
      id = "composeai.build-tasks"
      implementationClass = "ee.schimke.composeai.buildlogic.BuildTasksPlugin"
    }
    register("composeAiPlatformPublishing") {
      id = "composeai.maven-publishing-platform"
      implementationClass = "ee.schimke.composeai.buildlogic.ComposeAiPlatformPublishingPlugin"
    }
  }
}
