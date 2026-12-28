import org.gradle.api.file.ArchiveOperations
import org.gradle.api.file.FileSystemOperations
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import javax.inject.Inject

plugins {
    id("com.android.library")
    `maven-publish`
}

group = providers.gradleProperty("group").getOrElse("com.yasliks")
version = providers.gradleProperty("version").getOrElse("0.1.0")

@CacheableTask
abstract class ExtractLibbox : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val aar: RegularFileProperty

    @get:OutputFile
    abstract val classesJar: RegularFileProperty

    @get:OutputDirectory
    abstract val jniDirectory: DirectoryProperty

    @get:Inject
    abstract val archives: ArchiveOperations

    @get:Inject
    abstract val fileSystem: FileSystemOperations

    @TaskAction
    fun extract() {
        val archive = archives.zipTree(aar)
        val jar = classesJar.get().asFile
        val jni = jniDirectory.get().asFile
        val nativeLibraries = listOf("arm64-v8a/libbox.so", "armeabi-v7a/libbox.so")
        fileSystem.sync {
            from(archive)
            include("classes.jar")
            into(jar.parentFile)
        }
        fileSystem.sync {
            from(archive)
            include(nativeLibraries.map { "jni/$it" })
            includeEmptyDirs = false
            eachFile { relativePath = RelativePath(true, *relativePath.segments.drop(1).toTypedArray()) }
            into(jni)
        }
        check(jar.isFile && nativeLibraries.all { jni.resolve(it).isFile }) {
            "libbox.aar must contain classes.jar and libbox.so for ARM32 and ARM64. Fetch the AAR with Git LFS."
        }
    }
}

val extractLibbox = tasks.register<ExtractLibbox>("extractLibbox") {
    aar.set(layout.projectDirectory.file("libs/libbox.aar"))
    classesJar.set(layout.buildDirectory.file("generated/libbox/jar/classes.jar"))
    jniDirectory.set(layout.buildDirectory.dir("generated/libbox/jni"))
}

android {
    namespace = "com.yasliks.singbox"
    compileSdk = 37

    defaultConfig {
        minSdk = 26
        consumerProguardFiles("consumer-rules.pro")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    publishing {
        singleVariant("release") {
            withSourcesJar()
        }
    }
}

androidComponents {
    onVariants { variant ->
        requireNotNull(variant.sources.jniLibs).addGeneratedSourceDirectory(
            extractLibbox,
            ExtractLibbox::jniDirectory,
        )
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
    implementation(files(extractLibbox.flatMap(ExtractLibbox::classesJar)))
}

publishing {
    repositories {
        maven {
            name = "sdk"
            url = uri(layout.buildDirectory.dir("maven-repository"))
        }
    }
}

afterEvaluate {
    publishing {
        publications {
            register<MavenPublication>("release") {
                artifactId = "easy-singbox"
                from(components["release"])
            }
        }
    }
}
