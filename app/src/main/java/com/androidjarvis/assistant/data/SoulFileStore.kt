package com.androidjarvis.assistant.data

import android.content.Context
/** Compatibility facade for the editable SOUL.md in Payal's workspace. */
class SoulFileStore(context: Context) {
    private val workspace = PayalWorkspaceStore(context)

    fun read(): String = workspace.read("SOUL.md")

    fun write(text: String) = workspace.write("SOUL.md", text.take(MAX_SOUL_CHARS))

    companion object { private const val MAX_SOUL_CHARS = 12_000 }
}
