package com.flxrs.dankchat.data.api.seventv.dto

import androidx.annotation.Keep
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Keep
@Serializable
data class SevenTVEmoteDataDto(
    val listed: Boolean = true,
    val animated: Boolean = false,
    val flags: Long = 0L,
    val host: SevenTVEmoteHostDto,
    val owner: SevenTVEmoteOwnerDto? = null,
    @SerialName("name") val baseName: String = "",
) {

    val isTwitchDisallowed get() = (TWITCH_DISALLOWED_FLAG and flags) == TWITCH_DISALLOWED_FLAG

    companion object {
        private const val TWITCH_DISALLOWED_FLAG = 1L shl 24
    }
}
