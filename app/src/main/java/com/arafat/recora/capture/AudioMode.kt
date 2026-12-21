package com.arafat.recora.capture

enum class AudioMode(val id: String, val label: String) {
    NO_SOUND("no_sound", "No sound"),
    MEDIA_SOUNDS("media_sounds", "Media sounds"),
    MEDIA_AND_MIC("media_and_mic", "Media sounds and mic");

    companion object {
        fun fromId(id: String?): AudioMode {
            return entries.find { it.id == id } ?: MEDIA_SOUNDS
        }
    }
}
