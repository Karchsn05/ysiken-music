package com.ysiken.music.testutil

import java.io.File

/**
 * WP-01: testler makineye özel `c:/ysiken` yolu yerine proje kökünü
 * Gradle system property'sinden veya çalışma dizininden çözer.
 */
object ProjectPaths {

    fun root(): File {
        val candidates = buildList {
            System.getProperty("ysiken.project.root")?.let { add(File(it)) }
            System.getProperty("user.dir")?.let {
                val dir = File(it)
                add(dir)
                dir.parentFile?.let { parent -> add(parent) }
            }
        }
        return candidates.firstOrNull { File(it, "app/src/main").isDirectory }
            ?: candidates.firstOrNull { File(it, "src/main").isDirectory }?.parentFile
            ?: File(".").absoluteFile
    }

    /** `src/main/...` gibi app modülüne göreli yolu çözer. */
    fun appFile(relativePathFromApp: String): File =
        File(root(), "app/$relativePathFromApp")

    /** Proje köküne göreli yolu çözer. */
    fun rootFile(relativePathFromRoot: String): File =
        File(root(), relativePathFromRoot)
}
