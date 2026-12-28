package org.telegram.plugin

import com.android.build.api.artifact.SingleArtifact
import com.android.build.api.dsl.ApplicationExtension
import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import com.android.build.api.variant.ApplicationVariant
import com.android.build.gradle.internal.res.LinkApplicationAndroidResourcesTask
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.provider.Property
import org.gradle.kotlin.dsl.register
import org.telegram.tasks.GenerateStringResourceIdsAssetTask
import org.telegram.tasks.GenerateLottieMetadataAssetFileTask
import org.telegram.tasks.TelegramStringsTask

/** App-wide APK naming and optional version-code transformation before the ABI digit is appended. */
abstract class TelegramAppExtension {
    abstract val apkName: Property<String>
    abstract val versionCodeMultiplier: Property<Int>
    abstract val versionCodeOffset: Property<Int>
}

class TelegramBuildAppPlugin : Plugin<Project> {

    private companion object {
        // Last digit of the APK/AAB version code, by the "minApi" flavor.
        val ABI_VERSION_CODES = mapOf(
            "bundleAfat" to 1,
            "afat" to 9,
            // ZaStoGram standalone ABI splits. Keep the historical final digit so
            // each architecture remains upgrade-compatible with existing installs.
            "arm64" to 1,
            "armv7" to 2,
            "x86" to 3,
            "x64" to 4,
        )
    }

    override fun apply(project: Project) {
        val telegramModule = project.project(":TMessagesProj")
        val androidComponents =
            project.extensions.findByType(ApplicationAndroidComponentsExtension::class.java)
                ?: error("Apply com.android.application before org.telegram.build-app-plugin")
        val telegramApp = project.extensions.create("telegramApp", TelegramAppExtension::class.java)
        telegramApp.versionCodeMultiplier.convention(1)
        telegramApp.versionCodeOffset.convention(0)

        // Only release is built for every flavor; other build types only for afat.
        androidComponents.beforeVariants { variant ->
            val flavors = variant.productFlavors.map { it.second }
            // ZaStoGram's standalone module intentionally exposes every ABI flavor
            // for its custom build types as well as release (the old variantFilter
            // did the same before upstream moved filtering into this plugin).
            val zastoStandaloneVariant = project.path == ":TMessagesProj_AppStandalone" &&
                flavors.any { it in setOf("afat", "arm64", "armv7", "x86", "x64") }
            if (variant.buildType != "release" && "afat" !in flavors && !zastoStandaloneVariant) {
                variant.enable = false
            }
        }

        androidComponents.onVariants { variant ->
            val flavor = variant.productFlavors.single { it.first == "minApi" }.second
            val abiVersionCode = ABI_VERSION_CODES[flavor]
                ?: error("No version code digit for flavor '$flavor' in ${project.path}")
            val baseVersionCode = project.extensions.getByType(ApplicationExtension::class.java)
                .defaultConfig.versionCode
                ?: error("defaultConfig.versionCode is not set in ${project.path}")
            val transformedVersionCode = Math.addExact(
                Math.multiplyExact(baseVersionCode, telegramApp.versionCodeMultiplier.get()),
                telegramApp.versionCodeOffset.get(),
            )
            (variant as ApplicationVariant).outputs.forEach { output ->
                output.versionCode.set(Math.addExact(Math.multiplyExact(transformedVersionCode, 10), abiVersionCode))
                if (telegramApp.apkName.isPresent) {
                    output.outputFileName.set(telegramApp.apkName)
                }
            }
        }

        androidComponents.onVariants { variant ->
            val suffix = variant.name.replaceFirstChar { it.uppercase() }

            val task = project.tasks.register<TelegramStringsTask>(
                "generate${suffix}TelegramStrings"
            ) {
                stringsXml.from(
                    telegramModule.fileTree("src/main/res/values") {
                        include("strings.xml")
                    },
                    telegramModule.fileTree("src/zastogram/res/values") { include("strings.xml") },
                    project.fileTree("src/main/res/values") {
                        include("strings.xml")
                    },
                    project.fileTree("src/zastogram/res/values") { include("strings.xml") }
                )

                localizationFiles.from(
                    telegramModule.fileTree("src/main/res") {
                        include("values-*/strings.xml")
                    },
                    telegramModule.fileTree("src/zastogram/res") { include("values-*/strings.xml") },
                    project.fileTree("src/main/res") {
                        include("values-*/strings.xml")
                    },
                    project.fileTree("src/zastogram/res") { include("values-*/strings.xml") }
                )

                stringsOutputDir.set(
                    project.layout.buildDirectory.dir(
                        "generated/telegramStrings/${variant.name}/res"
                    )
                )

                assetsOutputDir.set(
                    project.layout.buildDirectory.dir(
                        "generated/telegramStrings/${variant.name}/assets"
                    )
                )

                stableIdsFile.set(
                    project.layout.buildDirectory.file(
                        "generated/telegramStrings/${variant.name}/stable-ids.txt"
                    )
                )

                resourcePackageName.set((variant as ApplicationVariant).applicationId)
            }

            variant.sources.res?.addGeneratedSourceDirectory(
                task,
                TelegramStringsTask::stringsOutputDir
            )

            variant.sources.assets?.addGeneratedSourceDirectory(
                task,
                TelegramStringsTask::assetsOutputDir
            )

            (variant as ApplicationVariant).androidResources.aaptAdditionalParameters.addAll(
                task.flatMap { telegramStringsTask ->
                    telegramStringsTask.stableIdsFile.map { stableIdsFile ->
                        listOf(
                            "--stable-ids",
                            stableIdsFile.asFile.absolutePath
                        )
                    }
                }
            )

            project.tasks.withType(LinkApplicationAndroidResourcesTask::class.java).configureEach {
                if (name == "process${suffix}Resources") {
                    dependsOn(task)

                    doFirst {
                        println("=== $path ===")
                        println("AAPT additional parameters:")
                        aaptAdditionalParameters.get().forEach {
                            println("  $it")
                        }
                    }
                }
            }
        }

        androidComponents.onVariants { variant ->
            val suffix = variant.name.replaceFirstChar { it.uppercase() }
            val task = project.tasks.register<GenerateStringResourceIdsAssetTask>("generate${suffix}StringResourceIdsAsset") {
                runtimeSymbolList.set(variant.artifacts.get(SingleArtifact.RUNTIME_SYMBOL_LIST))
                outputDir.set(project.layout.buildDirectory.dir("generated/stringResourceIds/${variant.name}/assets"))
            }
            variant.sources.assets?.addGeneratedSourceDirectory(task, GenerateStringResourceIdsAssetTask::outputDir)
        }

        androidComponents.onVariants { variant ->
            val suffix = variant.name.replaceFirstChar { it.uppercase() }
            val lottieTask = project.tasks.register<GenerateLottieMetadataAssetFileTask>("generate${suffix}LottieMeta") {
                runtimeSymbolList.set(variant.artifacts.get(SingleArtifact.RUNTIME_SYMBOL_LIST))
                variant.sources.res?.all?.let { layers ->
                    rawResourceDirs.from(
                        telegramModule.fileTree("src/main/res") {
                            include("raw*/*.json")
                        },
                        project.fileTree("src/main/res") {
                            include("raw*/*.json")
                        }
                    )
                }
            }

            variant.sources.assets?.addGeneratedSourceDirectory(lottieTask, GenerateLottieMetadataAssetFileTask::outputDir)
        }
    }
}
