import com.android.build.api.dsl.LibraryExtension
import org.gradle.api.tasks.compile.JavaCompile
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

allprojects {
    repositories {
        google()
        mavenCentral()
    }
}

val newBuildDir: Directory =
    rootProject.layout.buildDirectory
        .dir("../../build")
        .get()
rootProject.layout.buildDirectory.value(newBuildDir)

subprojects {
    val newSubprojectBuildDir: Directory = newBuildDir.dir(project.name)
    project.layout.buildDirectory.value(newSubprojectBuildDir)

    if (name == "tflite_flutter") {
        afterEvaluate {
            extensions.configure<LibraryExtension> {
                compileSdk = 37
            }
        }
    }

    tasks.withType<KotlinCompile>().configureEach {
        val javaCompileTaskName = name.replace("Kotlin", "JavaWithJavac")
        val javaTarget = tasks.named<JavaCompile>(javaCompileTaskName).get().targetCompatibility
        compilerOptions.jvmTarget.set(JvmTarget.fromTarget(javaTarget))
    }
}
subprojects {
    project.evaluationDependsOn(":app")
}

tasks.register<Delete>("clean") {
    delete(rootProject.layout.buildDirectory)
}
