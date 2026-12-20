package dev.frozenmilk.sinister.loaders

import dalvik.system.PathClassLoader
import dev.frozenmilk.sinister.SinisterImpl

class SlothClassLoader(val path: String, librarySearchPath: String, private val delegate: RootClassLoader, val classes: List<String>) : PathClassLoader(path, librarySearchPath, delegate) {
	private val classSet: Set<String> = classes.toHashSet()

	override fun loadClass(name: String, resolve: Boolean): Class<*> {
		return delegate.pinned(name) ?: run {
			if (!SinisterImpl.isTeamCodeClass(name) && name !in classSet) parent.loadClass(name)
			else super.loadClass(name, resolve)
		}
	}
}