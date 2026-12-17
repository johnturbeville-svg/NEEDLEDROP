package com.needledrop.domain

/** Minimal M3U/M3U8 reader/writer. Paths are '/'-separated. */
object M3u {
    fun parse(text: String, baseDir: String): List<String> =
        text.removePrefix("\uFEFF")
            .lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .map { resolve(it.replace('\\', '/'), baseDir) }

    fun write(paths: List<String>): String = buildString {
        append("#EXTM3U\n")
        paths.forEach { append(it).append('\n') }
    }

    private fun resolve(entry: String, baseDir: String): String {
        if (entry.contains("://")) return entry
        val joined = if (entry.startsWith("/")) entry else baseDir.trimEnd('/') + "/" + entry
        val parts = ArrayDeque<String>()
        for (p in joined.split('/')) {
            when (p) {
                "", "." -> {}
                ".." -> parts.removeLastOrNull()
                else -> parts.addLast(p)
            }
        }
        return "/" + parts.joinToString("/")
    }
}
