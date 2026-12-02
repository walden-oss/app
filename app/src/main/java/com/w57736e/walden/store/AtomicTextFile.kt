package com.w57736e.walden.store

import android.util.AtomicFile
import java.io.FileNotFoundException

internal fun AtomicFile.readOrNull(): String? = try {
    readFully().toString(Charsets.UTF_8)
} catch (_: FileNotFoundException) {
    null
}

internal fun AtomicFile.write(text: String) {
    val output = startWrite()
    try {
        output.write(text.toByteArray(Charsets.UTF_8))
        finishWrite(output)
    } catch (error: Exception) {
        failWrite(output)
        throw error
    }
}
