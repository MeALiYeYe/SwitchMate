package com.switchmate

import java.util.concurrent.TimeUnit

/** 通过 su 执行 root 命令，兼容 Magisk / KernelSU / APatch。 */
object RootShell {

    data class CommandResult(val exitCode: Int, val stdout: String, val stderr: String) {
        val ok: Boolean get() = exitCode == 0
        val combined: String get() = listOf(stdout, stderr).filter { it.isNotBlank() }.joinToString(" | ").trim()
    }

    fun checkRoot(): CommandResult = run("id", 4000).let {
        if (it.ok && it.stdout.contains("uid=0")) it.copy(stdout = "已获取 root")
        else it.copy(exitCode = if (it.ok) 1 else it.exitCode, stderr = it.stderr.ifBlank { "未获得 root 授权，请在 root 管理器中允许本应用" })
    }

    fun run(command: String, timeoutMs: Long = 6000): CommandResult = runCatching {
        val process = ProcessBuilder("su", "-c", command)
            .redirectErrorStream(false)
            .start()
        val out = StringBuilder()
        val err = StringBuilder()
        val outThread = Thread {
            process.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                reader.forEachLine { out.appendLine(it) }
            }
        }
        val errThread = Thread {
            process.errorStream.bufferedReader(Charsets.UTF_8).use { reader ->
                reader.forEachLine { err.appendLine(it) }
            }
        }
        outThread.start()
        errThread.start()
        val done = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
        if (!done) {
            process.destroyForcibly()
            return@runCatching CommandResult(-1, out.toString(), "命令执行超时")
        }
        outThread.join(500)
        errThread.join(500)
        CommandResult(process.exitValue(), out.toString(), err.toString())
    }.getOrElse { CommandResult(-1, "", it.message ?: "su 执行失败") }
}
