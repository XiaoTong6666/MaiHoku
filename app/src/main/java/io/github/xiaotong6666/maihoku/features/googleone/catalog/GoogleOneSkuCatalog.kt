package io.github.xiaotong6666.maihoku.features.googleone.catalog

import android.content.Context
import io.github.xiaotong6666.maihoku.R
import io.github.xiaotong6666.maihoku.hook.ModuleResources

/** Additional product identifiers from the December 2026 research archives. */
internal object GoogleOneSkuCatalog {
    val defaultProducts = listOf(
        "g1.play.20tb",
        "g1.play.ai.pro",
        "g1.30tb",
        "g1.2tb.ai.subs_variant",
        "g1.2tb.ai.18months_eft",
        "g1.2tb.ai.15months_eft",
        "g1.2tb.ai.12months_eft",
        "g1.2tb.ai.6months_eft",
        "g1.2tb.ai.4months_eft",
        "g1.2tb.ai.3months_eft",
        "g1.2tb.ai.2months_eft",
        "g1.2tb.ai.1month_eft",
        "g1.2tb.ai.9months_eft",
        "g1.5tb.ai.12months_eft",
        "g1.5tb.ai.6months_eft",
        "g1.30tb.ai.12months_eft",
        "g1.play.2tb.ai",
        "g1.play.2tb.ai.student",
        "g1.play.ai",
        "g1.ai.2tb.12months_eft",
        "g1.ai.5tb.12months_eft",
        "g1.gemini.2tb.12months_eft",
    )

    val archiveCandidates = listOf(
        "g1.2tb.ai.12months_eft.2",
        "g1.2tb.ai.12months_eft.3",
        "g1.2tb.ai.6months_eft.2",
        "g1.2tb.ai.6months_eft.3",
        "g1.play.sapphire",
        "g1.play.helium.student",
        "g1.2tb.ai.annual.1y_ip_50p_ghostbusters",
        "g1.2tb.ai.annual.1year_ip_40p_alien",
        "g1.workspace_addon",
    )

    enum class Source { DEFAULT, PUBLIC_CATALOG, RESEARCH_ARCHIVE, GENERATED }

    fun source(productId: String): Source = when {
        productId in defaultProducts -> Source.DEFAULT
        productId in GoogleOneObservedSkus.productIds -> Source.PUBLIC_CATALOG
        productId in archiveCandidates -> Source.RESEARCH_ARCHIVE
        else -> Source.GENERATED
    }

    /** JSON export uses the stable export label; UI uses the resource ID. */
    enum class Family(val exportLabel: String, val labelRes: Int) {
        AI_PLUS_STUDENT("Google AI Plus / student", R.string.googleone_family_ai_plus_student),
        AI_PLUS_400("Google AI Plus / 400 GB", R.string.googleone_family_ai_plus_400),
        AI_ULTRA_20("Google AI Ultra / 20 TB", R.string.googleone_family_ai_ultra_20),
        AI_ULTRA_30("Google AI Ultra / 30 TB", R.string.googleone_family_ai_ultra_30),
        AI_ULTRA_UNVERIFIED("Google AI Ultra / unverified tier", R.string.googleone_family_ai_ultra_unverified),
        AI_PRO_RESEARCH("Google AI Pro / research label", R.string.googleone_family_ai_pro_research),
        AI_PLAY_2TB("Google AI / Play 2 TB (tier unverified)", R.string.googleone_family_ai_play_2tb),
        WORKSPACE_ADDON("Workspace add-on", R.string.googleone_family_workspace_addon),
        ONE_30GB("Google One / 30 GB", R.string.googleone_family_one_30gb),
        ONE_100GB("Google One / 100 GB", R.string.googleone_family_one_100gb),
        ONE_200GB("Google One / 200 GB", R.string.googleone_family_one_200gb),
        ONE_2TB("Google One / 2 TB", R.string.googleone_family_one_2tb),
        ONE_5TB("Google One / 5 TB", R.string.googleone_family_one_5tb),
        ONE_10TB("Google One / 10 TB", R.string.googleone_family_one_10tb),
        UNCLASSIFIED("Unclassified / verify Play details", R.string.googleone_family_unclassified),
    }

    fun family(productId: String): String = familyType(productId).exportLabel

    fun familyLabel(context: Context, productId: String): String = ModuleResources.text(context, familyType(productId).labelRes)

    fun sourceLabel(context: Context, productId: String): String {
        val id = when (source(productId)) {
            Source.DEFAULT -> R.string.googleone_source_default
            Source.PUBLIC_CATALOG -> R.string.googleone_source_public_catalog
            Source.RESEARCH_ARCHIVE -> R.string.googleone_source_research_archive
            Source.GENERATED -> R.string.googleone_source_generated
        }
        return ModuleResources.text(context, id)
    }

    private fun familyType(productId: String): Family {
        val body = productId.removePrefix("g1.")
        return when {
            body.startsWith("play.helium.student") -> Family.AI_PLUS_STUDENT

            body.startsWith("play.helium") || body.startsWith("helium") -> Family.AI_PLUS_400

            body.startsWith("20tb") || body.startsWith("play.20tb") -> Family.AI_ULTRA_20

            body.startsWith("30tb") || body.startsWith("play.30tb") ||
                body.startsWith("ai.pro") || body.startsWith("play.ai.pro") -> Family.AI_ULTRA_30

            body.startsWith("ai.ultra") || body.startsWith("play.ai.ultra") -> Family.AI_ULTRA_UNVERIFIED

            body.startsWith("2tb.ai") || body.startsWith("5tb.ai") ||
                body.startsWith("ai.2tb") || body.startsWith("ai.5tb") ||
                body.startsWith("gemini.2tb") || body.startsWith("play.sapphire") -> Family.AI_PRO_RESEARCH

            body.startsWith("play.2tb.ai") -> Family.AI_PLAY_2TB

            body.startsWith("workspace_addon") -> Family.WORKSPACE_ADDON

            body.startsWith("30gb") -> Family.ONE_30GB

            body.startsWith("100gb") -> Family.ONE_100GB

            body.startsWith("200gb") -> Family.ONE_200GB

            body.startsWith("2tb") -> Family.ONE_2TB

            body.startsWith("5tb") -> Family.ONE_5TB

            body.startsWith("10tb") -> Family.ONE_10TB

            else -> Family.UNCLASSIFIED
        }
    }
}
