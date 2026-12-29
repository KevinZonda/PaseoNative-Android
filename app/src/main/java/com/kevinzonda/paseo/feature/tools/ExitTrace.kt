package com.kevinzonda.paseo.feature.tools

import java.io.InputStream

// Never store a raw trace. The dump can include other processes, URLs in thread
// names, lock details, paths, register contents and arbitrary exception messages.
internal object ExitTrace {
    private const val MaxBytes = 512 * 1024
    private const val MaxFrames = 48
    private val pidHeader = Regex("""----- pid (\d+) .*""")
    private val threadHeader = Regex(""""(main|RenderThread)" .*\btid=\d+.*""")
    private val javaFrame = Regex("""at ([\w$<>.-]{1,240})\([^()]*\)""")
    private val lineNumber = Regex(""":(\d{1,7})\)$""")
    private val nativeFrame = Regex(
        """(?:native:\s*)?#\d+\s+pc\s+([a-fA-F0-9]{1,16})\s+(?:\S*/)?(lib[\w.-]{1,80}\.so)(?:\s+.*)?"""
    )
    private val symbol = Regex(""" \((?:\(anonymous namespace\)::)?([\w$:~.]{1,160})(?=[+(<)])""")

    fun read(pid: Int, open: () -> InputStream?): String? = try {
        open()?.use { parse(it.readNBytes(MaxBytes).toString(Charsets.UTF_8), pid) }
    } catch (_: Exception) {
        // The system may have evicted the trace since listing this exit.
        null
    }

    private fun parse(dump: String, pid: Int): String? {
        val threads = linkedMapOf<String, MutableList<String>>()
        var frames: MutableList<String>? = null
        for (raw in dump.lineSequence()) {
            val line = raw.trim()
            if (line.startsWith("----- end ")) break
            if (line.startsWith("----- pid ")) {
                if (threads.isNotEmpty() || pidHeader.matchEntire(line)?.groupValues?.get(1)?.toIntOrNull() != pid) break
                continue
            }
            if (line.startsWith('"')) {
                val name = threadHeader.matchEntire(line)?.groupValues?.get(1)
                frames = name?.let { threads.getOrPut(it) { mutableListOf() } }
                continue
            }
            if (frames == null || frames.size >= MaxFrames || line.length > 2048) continue
            val java = javaFrame.matchEntire(line)
            if (java != null) {
                val number = lineNumber.find(line)?.groupValues?.get(1)
                frames.add("  at " + java.groupValues[1] + (number?.let { ":$it" } ?: ""))
                continue
            }
            val native = nativeFrame.matchEntire(line) ?: continue
            val method = symbol.find(line)?.groupValues?.get(1)
            frames.add("  pc " + native.groupValues[1] + " " + native.groupValues[2] +
                (method?.let { " $it" } ?: ""))
        }
        return threads.filterValues { it.isNotEmpty() }.entries.joinToString("\n\n") { (name, stack) ->
            name + "\n" + stack.joinToString("\n")
        }.ifEmpty { null }
    }
}
