package eu.kanade.translation.recognizer

import tachiyomi.core.common.preference.Preference

enum class OcrEngineCategory {
    LOCAL_OFFLINE,
    ONLINE_API,
}

enum class OcrEngineType(
    val preferenceValue: Int,
    val category: OcrEngineCategory,
    val requiresApiKey: Boolean = false,
) {
    ML_KIT(0, OcrEngineCategory.LOCAL_OFFLINE),
    PADDLE_OCR(1, OcrEngineCategory.LOCAL_OFFLINE),
    AUTO_SMART(2, OcrEngineCategory.LOCAL_OFFLINE),
    DBNET_HYBRID(3, OcrEngineCategory.LOCAL_OFFLINE),
    OCR_SPACE(4, OcrEngineCategory.ONLINE_API, requiresApiKey = true),
    GEMINI_VISION(5, OcrEngineCategory.ONLINE_API, requiresApiKey = true),
    GOOGLE_CLOUD_VISION(6, OcrEngineCategory.ONLINE_API, requiresApiKey = true),
    AZURE_AI_VISION(7, OcrEngineCategory.ONLINE_API, requiresApiKey = true),
    CUSTOM_VISION_API(8, OcrEngineCategory.ONLINE_API, requiresApiKey = true),
    PC_SERVER(9, OcrEngineCategory.ONLINE_API),
    ;

    fun supports(language: TextRecognizerLanguage): Boolean = true

    val isLocalOffline: Boolean
        get() = category == OcrEngineCategory.LOCAL_OFFLINE

    val isOnlineApi: Boolean
        get() = category == OcrEngineCategory.ONLINE_API

    companion object {
        val DEFAULT_RECOMMENDED: OcrEngineType = AUTO_SMART

        val localEntries: List<OcrEngineType>
            get() = entries.filter { it.isLocalOffline }

        val onlineEntries: List<OcrEngineType>
            get() = entries.filter { it.isOnlineApi }

        fun fromPreferenceValue(value: Int): OcrEngineType {
            return entries.firstOrNull { it.preferenceValue == value } ?: DEFAULT_RECOMMENDED
        }

        fun fromPref(preference: Preference<Int>): OcrEngineType {
            val storedValue = preference.get()
            val type = fromPreferenceValue(storedValue)
            if (type.preferenceValue != storedValue) {
                preference.set(type.preferenceValue)
            }
            return type
        }
    }
}
