package io.github.xiaotong6666.maihoku.features.telegram.translation

import app.nekogram.translator.GoogleAppTranslator

internal object GoogleTranslationBackend : TranslationBackend {
    override fun translate(
        text: String,
        targetLanguage: String,
    ): TranslationResult {
        if (text.isBlank()) {
            return TranslationResult(text = text, sourceLanguage = null)
        }

        val result = GoogleAppTranslator.translateSync(text, null, targetLanguage)
        return TranslationResult(
            text = result.translation,
            sourceLanguage = result.sourceLanguage,
        )
    }
}
