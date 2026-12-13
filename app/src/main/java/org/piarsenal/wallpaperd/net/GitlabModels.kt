package org.piarsenal.wallpaperd.net

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class GlEntry(
    val path: String = "",
    val type: String = ""            // "blob" (file) or "tree" (dir)
)

@Serializable
data class GlProject(
    @SerialName("default_branch") val defaultBranch: String? = null
)
