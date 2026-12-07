package eu.kanade.translation.recognizer

import android.content.Context
import eu.kanade.translation.detection.createExperimentalDbnetOcrEngine
import eu.kanade.translation.recognizer.online.AzureVisionOcrEngine
import eu.kanade.translation.recognizer.online.CustomVisionOcrEngine
import eu.kanade.translation.recognizer.online.GeminiVisionOcrEngine
import eu.kanade.translation.recognizer.online.GoogleCloudVisionOcrEngine
import eu.kanade.translation.recognizer.online.OcrSpaceEngine
import eu.kanade.translation.recognizer.online.PcServerOcrEngine
import tachiyomi.domain.translation.TranslationPreferences
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

object OcrEngineFactory {

    fun create(
        context: Context,
        type: OcrEngineType,
        language: TextRecognizerLanguage,
        preferences: TranslationPreferences = Injekt.get(),
    ): OcrEngine {
        return when (type) {
            OcrEngineType.ML_KIT -> MlKitOcrEngine(context, language)
            OcrEngineType.PADDLE_OCR -> PaddleOcrEngine(context, language)
            OcrEngineType.AUTO_SMART -> SmartOcrEngine(context, language, preferences)
            OcrEngineType.DBNET_HYBRID -> createExperimentalDbnetOcrEngine(
                context = context,
                existing = MlKitOcrEngine(context, language),
                enabled = { true },
            )
            OcrEngineType.OCR_SPACE -> OcrSpaceEngine(language, preferences)
            OcrEngineType.GEMINI_VISION -> GeminiVisionOcrEngine(language, preferences)
            OcrEngineType.GOOGLE_CLOUD_VISION -> GoogleCloudVisionOcrEngine(language, preferences)
            OcrEngineType.AZURE_AI_VISION -> AzureVisionOcrEngine(language, preferences)
            OcrEngineType.CUSTOM_VISION_API -> CustomVisionOcrEngine(language, preferences)
            OcrEngineType.PC_SERVER -> PcServerOcrEngine(context, language, preferences)
        }
    }
}
