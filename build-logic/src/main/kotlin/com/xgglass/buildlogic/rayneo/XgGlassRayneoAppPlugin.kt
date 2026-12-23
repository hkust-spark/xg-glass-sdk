package com.xgglass.buildlogic.rayneo

import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.model.ObjectFactory
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Copy
import org.gradle.api.tasks.Sync
import java.io.File
import javax.inject.Inject

abstract class XgGlassRayneoExtension @Inject constructor(objects: ObjectFactory) {
    val hostProjectPath: Property<String> = objects.property(String::class.java).convention(":xgglass_rayneo_glass_host")
    val logicProjectPath: Property<String> = objects.property(String::class.java).convention(":xgglass_app_logic")
    val appEntryClass: Property<String> = objects.property(String::class.java)
    /** Directory containing RayNeo/Mercury AARs (e.g., MercuryAndroidSDK*.aar + RayNeoIPCSDK*.aar). */
    val mercuryAarDir: Property<String> = objects.property(String::class.java)
    val assetApkName: Property<String> = objects.property(String::class.java).convention("rayneo_glass_app.apk")
    val variant: Property<String> = objects.property(String::class.java).convention("debug")
}

/**
 * Project plugin: applied to the phone-side app module.
 *
 * It:
 * - ensures the generated RayNeo glass-host project has the correct placeholders (entry class + logic module)
 * - builds the glass-host APK
 * - copies it into the phone app's assets so `connect()` can install it
 */
class XgGlassRayneoAppPlugin : Plugin<Project> {
    override fun apply(project: Project) {
        val ext = project.extensions.create("xgRayneo", XgGlassRayneoExtension::class.java)

        project.afterEvaluate {
            val hostPath = ext.hostProjectPath.get()
            val hostProject = project.rootProject.findProject(hostPath)
                ?: error("RayNeo host project not found: $hostPath. Did you apply com.xgglass.rayneo.settings in settings.gradle(.kts)?")

            val logicPath = ext.logicProjectPath.get()
            project.rootProject.findProject(logicPath)
                ?: error("RayNeo logic project not found: $logicPath. Create this module for shared business logic.")

            val entryClass = ext.appEntryClass.orNull?.trim().orEmpty()
            require(entryClass.isNotBlank()) { "xgRayneo.appEntryClass is required (fully-qualified UniversalAppEntry class name)." }

            // Sync vendor SDK AARs into the generated host module.
            val mercuryDir = ext.mercuryAarDir.orNull
                ?.trim()
                ?.also { configured ->
                    require(configured.isNotBlank()) {
                        "xgRayneo.mercuryAarDir is required to enable RayNeo UI/navigation (Mercury SDK). " +
                            "Point it to a directory containing MercuryAndroidSDK*.aar and RayNeoIPCSDK*.aar."
                    }
                }
                ?: findDefaultMercuryAarDir(project).orEmpty()
            require(mercuryDir.isNotBlank()) {
                "xgRayneo.mercuryAarDir is required to enable RayNeo UI/navigation (Mercury SDK). " +
                    "Point it to a directory containing MercuryAndroidSDK*.aar and RayNeoIPCSDK*.aar.\n" +
                    "Tried defaults: third_party/rayneo/aar, vendor/rayneo/aar, ../xg-glass-sdk/third_party/rayneo/aar, ../../xg-glass-sdk/third_party/rayneo/aar"
            }
            val mercurySrcDir = File(mercuryDir)
            require(mercurySrcDir.exists() && mercurySrcDir.isDirectory) { "xgRayneo.mercuryAarDir is not a directory: $mercuryDir" }

            // Patch the generated host module files before any possible skip so the included
            // host project can still configure without placeholder dependency paths.
            patchHostFiles(hostProject.projectDir, logicProjectPath = logicPath, appEntryClass = entryClass)

            val mercuryAars = mercurySrcDir.listFiles()
                ?.filter { it.isFile && it.extension.equals("aar", ignoreCase = true) }
                .orEmpty()
            require(mercuryAars.all { it.extension == "aar" }) {
                "RayNeo SDK filenames must use the lowercase .aar extension so Gradle includes every validated SDK."
            }
            RayneoSdkChecksums.validate(mercurySrcDir, mercuryAars)
            if (mercuryAars.isEmpty()) {
                project.logger.warn(
                    "RayNeo glasses host skipped: no vendor AARs found in ${mercurySrcDir.absolutePath}. " +
                        "RayNeo support needs MercuryAndroidSDK*.aar + RayNeoIPCSDK*.aar -- download from https://rayneo.gitbook.io/rayneo-devdoc " +
                        "(ARDK下载 / IPC SDK pages); see third_party/rayneo/aar/README.md. Other devices are unaffected."
                )
                return@afterEvaluate
            }
            for (prefix in listOf("MercuryAndroidSDK", "RayNeoIPCSDK")) {
                val matches = mercuryAars.filter { it.name.startsWith(prefix, ignoreCase = true) }
                require(matches.size == 1) {
                    "Expected exactly one $prefix*.aar in $mercuryDir; found ${matches.map { it.name }}. " +
                        "Keep one version of both the Mercury and IPC SDKs."
                }
            }

            val variant = ext.variant.get()
            val variantCap = variant.replaceFirstChar { c -> if (c.isLowerCase()) c.titlecase() else c.toString() }
            val hostApk = File(hostProject.projectDir, "build/outputs/apk/$variant/${hostProject.name}-$variant.apk")

            val assetsDir = File(project.projectDir, "src/main/assets")
            // Own a separate directory so removing stale SDKs never deletes app-owned libraries.
            val hostLibsDir = File(hostProject.projectDir, "build/xgglass/rayneo-libs")
            val syncMercuryAars = project.tasks.register(
                "syncRayneoMercuryAars",
                Sync::class.java,
                object : org.gradle.api.Action<Sync> {
                    override fun execute(t: Sync) {
                        t.from(File(mercurySrcDir, "."))
                        t.include("*.aar")
                        t.into(hostLibsDir)
                    }
                }
            )
            // Copying the APK and syncing AARs as sibling dependencies does not order
            // host compilation. The host must finish syncing before any build work.
            hostProject.tasks.matching { it.name == "preBuild" || it.name == "pre${variantCap}Build" }
                .configureEach { dependsOn(syncMercuryAars) }
            val copyTask = project.tasks.register(
                "copyRayneoHostApk",
                Copy::class.java,
                object : org.gradle.api.Action<Copy> {
                    override fun execute(t: Copy) {
                        t.dependsOn(syncMercuryAars)
                        t.dependsOn("${hostProject.path}:assemble$variantCap")
                        t.from(hostApk)
                        t.into(assetsDir)
                        t.rename { _: String -> ext.assetApkName.get() }
                    }
                }
            )

            // Ensure the APK is present before building/running the phone app.
            project.tasks.matching { it.name == "pre${variantCap}Build" }.configureEach {
                dependsOn(copyTask)
            }
        }
    }

    private fun findDefaultMercuryAarDir(project: Project): String? {
        // Heuristics for common repo layouts:
        // - xg-glass init template might place vendor AARs under consumer root: third_party/rayneo/aar (preferred)
        // - keep vendor/rayneo/aar as backward compatible fallback
        // - in-repo development might keep vendor AARs under the SDK checkout: ../../xg-glass-sdk/third_party/rayneo/aar
        val root = project.rootProject.rootDir
        val candidates = listOf(
            File(root, "third_party/rayneo/aar"),
            File(root, "vendor/rayneo/aar"),
            File(root, "../xg-glass-sdk/third_party/rayneo/aar"),
            File(root, "../../xg-glass-sdk/third_party/rayneo/aar"),
            File(root, "vendor/rayneo/aar"),
            File(root, "../xg-glass-sdk/vendor/rayneo/aar"),
            File(root, "../../xg-glass-sdk/vendor/rayneo/aar"),
        )
        return candidates
            .firstOrNull { dir -> dir.isDirectory }
            ?.absolutePath
    }

    private fun patchHostFiles(hostDir: File, logicProjectPath: String, appEntryClass: String) {
        val buildFile = File(hostDir, "build.gradle.kts")
        val manifestFile = File(hostDir, "src/main/AndroidManifest.xml")

        if (buildFile.exists()) {
            val updated = buildFile.readText()
                .replace("__XG_LOGIC_PROJECT__", logicProjectPath)
            buildFile.writeText(updated)
        }

        if (manifestFile.exists()) {
            // Match the attribute rather than the placeholder, which is gone after the first build:
            // the entry class can still change later.
            val current = manifestFile.readText()
            val updated = ENTRY_CLASS_VALUE.replace(current) { it.groupValues[1] + appEntryClass + it.groupValues[2] }
            if (updated != current) manifestFile.writeText(updated)
        }
    }

    private companion object {
        val ENTRY_CLASS_VALUE = Regex("(android:name=\"com\\.xgglass\\.app_entry_class\"\\s+android:value=\")[^\"]*(\")")
    }
}
