package anystream.models.api

import kotlinx.serialization.Serializable

/**
 * Wire form of a row from the V2 `setting` table. Mirrors every column so the
 * UI can render a generated form (title / description / type / constraints).
 */
@Serializable
data class SettingView(
    val key: String,
    val value: String,
    val type: String,
    val tier: String,
    val category: String,
    val title: String,
    val description: String,
    val defaultValue: String,
    val constraints: String?,
    val updatedAt: Long,
)

@Serializable
data class SettingUpdateRequest(
    val value: String,
)
