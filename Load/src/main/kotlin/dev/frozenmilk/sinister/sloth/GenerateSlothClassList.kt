package dev.frozenmilk.sinister.sloth

import org.gradle.api.DefaultTask
import org.gradle.api.file.Directory
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFile
import org.gradle.api.provider.ListProperty
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.work.DisableCachingByDefault

/**
 * Generates an asset file listing all compiled project classes in TeamCode so the
 * Sloth runtime knows which classes to isolate and hot reload regardless of package.
 */
@DisableCachingByDefault(because = "Fast directory scan generating a small text file")
abstract class GenerateSlothClassList : DefaultTask() {
	@get:InputFiles
	@get:PathSensitive(PathSensitivity.RELATIVE)
	abstract val classJars: ListProperty<RegularFile>

	@get:InputFiles
	@get:PathSensitive(PathSensitivity.RELATIVE)
	abstract val classDirs: ListProperty<Directory>

	@get:OutputDirectory
	abstract val outputDir: DirectoryProperty

	@TaskAction
	fun execute() {
		val classNames = sortedSetOf<String>()

		for (dir in classDirs.get()) {
			val root = dir.asFile
			if (!root.exists()) continue
			root.walkTopDown()
				.filter { it.isFile && it.extension == "class" }
				.forEach { file ->
					val relativePath = file.relativeTo(root).invariantSeparatorsPath
					if (relativePath.startsWith("META-INF/") || relativePath == "module-info.class") {
						return@forEach
					}
					val className = relativePath
						.removeSuffix(".class")
						.replace('/', '.')
					classNames.add(className)
				}
		}

		val outFile = outputDir.file(CLASS_LIST_ASSET_NAME).get().asFile
		outFile.parentFile.mkdirs()
		outFile.writeText(classNames.joinToString("\n"))
	}

	companion object {
		const val CLASS_LIST_ASSET_NAME = "sloth_teamcode_classes.txt"
	}
}
