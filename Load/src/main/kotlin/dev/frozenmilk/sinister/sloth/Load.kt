package dev.frozenmilk.sinister.sloth

import com.android.build.api.artifact.ScopedArtifact
import com.android.build.api.variant.AndroidComponentsExtension
import com.android.build.api.variant.ScopedArtifacts
import org.gradle.api.Plugin
import org.gradle.api.Project
import java.util.Locale

private const val DEX_BASE_NAME_CONVENTION = "sloth_intermediate"
private const val BUNDLE_BASE_NAME_CONVENTION = "to_load"
private const val DEPLOY_LOCATION_CONVENTION = "/storage/emulated/0/FIRST/dairy/sloth"

class Load : Plugin<Project> {
	override fun apply(project: Project) {
		val androidComponents = project.extensions.getByType(AndroidComponentsExtension::class.java)

		val outputDir = project.layout.buildDirectory.dir("libs")
		val adb = androidComponents.sdkComponents.adb

		val settings = project.extensions.create("load", LoadSettings::class.java)

		androidComponents.onVariants { variant ->
			val capVariant = variant.name.replaceFirstChar {
				if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString()
			}
			val generateClassList = project.tasks.register(
				"generateSlothClassList$capVariant",
				GenerateSlothClassList::class.java,
			) { task ->
				task.group = "build"
			}

			variant.artifacts.forScope(ScopedArtifacts.Scope.PROJECT)
				.use(generateClassList)
				.toGet(
					ScopedArtifact.CLASSES,
					GenerateSlothClassList::classJars,
					GenerateSlothClassList::classDirs,
				)

			variant.sources.assets?.addGeneratedSourceDirectory(
				generateClassList,
				GenerateSlothClassList::outputDir,
			)
		}

		val dexSloth = project.tasks.register("dexSloth", DexSloth::class.java) { task ->
			task.group = "build"

			task.getOutputDir().set(outputDir)
			task.getDexBaseName().set(DEX_BASE_NAME_CONVENTION)

			task.dependsOn("dexBuilderDebug")
		}
		val assembleSloth = project.tasks.register("assembleSloth", AssembleSloth::class.java) { task ->
			task.group = "build"

			task.getOutputDir().set(outputDir)
			task.getDexBaseName().set(DEX_BASE_NAME_CONVENTION)
			task.getBundleBaseName().set(BUNDLE_BASE_NAME_CONVENTION)

			task.dependsOn(dexSloth)
		}
		project.tasks.register("deploySloth", DeploySloth::class.java) { task ->
			task.group = "install"

			task.getAdbExecutable().set(adb)
			task.getOutputDir().set(outputDir)
			task.getBundleBaseName().set(BUNDLE_BASE_NAME_CONVENTION)
			task.getDeployLocation().set(DEPLOY_LOCATION_CONVENTION)
			task.getSettings().set(settings)

			task.dependsOn(assembleSloth)
		}

		val removeSlothRemote = project.tasks.register("removeSlothRemote", RemoveRemoteSloth::class.java) { task ->
			task.group = "install"

			task.getAdbExecutable().set(adb)
			task.getDeployLocation().set(DEPLOY_LOCATION_CONVENTION)
			task.getSettings().set(settings)
		}

		project.afterEvaluate {
			it.getTasksByName("installDebug", false).forEach { task ->
				task.dependsOn(removeSlothRemote)
			}
			it.getTasksByName("installRelease", false).forEach { task ->
				task.dependsOn(removeSlothRemote)
			}
		}
	}
}