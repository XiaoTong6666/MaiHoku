package io.github.xiaotong6666.maihoku.features.googleone.catalog

/** Ordered SKU candidate vectors migrated from the December 2026 research archives. */
internal object ArchiveSkuProfiles {
    enum class Profile {
        SWEEP,
        NEW_SCAN,
        NEW_SCAN_ALL,
        NEW_DIFF,
        ULTRA_NARROW,
        ULTRA_WIDE,
        INTRO_PRICE,
        BLACK_FRIDAY,
        AI_PRO,
        UPGRADE_PROBE,
    }

    private val sweepSizes = listOf(
        "30gb", "100gb", "200gb", "2tb",
        "5tb", "10tb", "20tb", "30tb",
        "helium",
    )

    private val sweepSuffixes = listOf(
        "", ".annual", ".v2", ".ai",
        ".ai.annual", ".ai.subs_variant", ".subs_variant", ".1month_eft",
        ".3months_eft", ".6months_eft", ".12months_eft", ".3months_ip_90p",
        ".3months_ip_85p", ".3months_ip_80p", ".3months_ip_75p", ".3months_ip_90p.acq",
        ".3months_ip_85p.acq", ".3months_ip_83p.acq", ".3months_ip_75p.acq",
    )

    private val sweepPlayExtra = listOf(
        "g1.play", "g1.play.ai", "g1.play.ai.pro", "g1.play.ai.plus",
        "g1.play.ai.ultra", "g1.play.pro", "g1.play.plus", "g1.play.home",
        "g1.play.health", "g1.play.helium", "g1.play.30gb", "g1.play.100gb",
        "g1.play.200gb", "g1.play.2tb", "g1.play.5tb", "g1.play.10tb",
        "g1.play.20tb", "g1.play.30tb",
    )

    private val sweepAiExtra = listOf(
        "g1.ai", "g1.ai.pro", "g1.ai.plus", "g1.ai.ultra",
        "g1.ai.pro.annual", "g1.ai.ultra.annual", "g1.ai.pro.subs_variant", "g1.ai.ultra.subs_variant",
        "g1.ai.plus.subs_variant", "g1.ai.ultra.3months_ip_90p.acq", "g1.ai.ultra.3months_ip_75p.acq", "g1.30tb.ai",
        "g1.30tb.ai.subs_variant", "g1.20tb.ai", "g1.20tb.ai.subs_variant", "g1.5tb.ai",
        "g1.5tb.ai.subs_variant",
    )

    private val sweepIosExtra = listOf(
        "g1.ios.30gb.m",
        "g1.ios.100gb.m",
        "g1.ios.12tb.m",
        "g1.ios.20tb.m",
        "g1.ios.20tb.m.v2",
        "g1.ios.30tb.m",
        "g1.ios.30tb.ai.pro.m",
    )

    private val sweepAddons = listOf(
        "g1.youtube_premium_individual_add_on", "g1.youtube_premium_family_add_on", "g1.home_premium", "g1.health_premium",
        "g1.pro", "g1.plus", "g1.premium", "g1.ultra",
        "g1.ultra.20tb", "g1.ultra.30tb", "g1.30gb.lite",
    )

    private val newScan = listOf(
        "g1.20tb.v2", "g1.play.10tb", "g1.30tb.ai", "g1.30tb.ai.subs_variant",
        "g1.20tb.ai", "g1.20tb.ai.subs_variant", "g1.5tb.ai", "g1.5tb.ai.subs_variant",
        "g1.ai.ultra", "g1.ai.ultra.annual", "g1.ai.ultra.subs_variant", "g1.ai.pro.annual",
        "g1.ai.pro.subs_variant", "g1.ai.plus.subs_variant", "g1.20tb.12months_eft", "g1.30tb.12months_eft",
        "g1.20tb.1month_eft", "g1.30tb.1month_eft", "g1.30gb.3months_ip_83p.acq", "g1.100gb.3months_ip_83p.acq",
        "g1.200gb.3months_ip_83p.acq", "g1.helium.3months_ip_83p.acq", "g1.20tb.3months_ip_90p.acq", "g1.20tb.3months_ip_75p.acq",
        "g1.ai.ultra.3months_ip_90p.acq", "g1.ai.ultra.3months_ip_75p.acq", "g1.100gb.subs_variant", "g1.200gb.subs_variant",
        "g1.30gb.lite", "g1.play.100gb", "g1.play.200gb", "g1.play.30gb",
        "g1.play.2tb.ai.subs_variant", "g1.play.2tb.subs_variant",
    )

    /** Product IDs from ultra0_opt PLAN_SPEC, in the archive's insertion order. */
    private val planSpecProducts = listOf(
        "g1.2tb.ai.subs_variant", "g1.5tb", "g1.10tb", "g1.20tb", "g1.30tb", "g1.play.20tb",
        "g1.20tb.3months_ip_75p.acq", "g1.play.ai.pro", "g1.play.helium", "g1.2tb.subs_variant",
        "g1.2tb.3months_eft", "g1.5tb.3months_ip_75p.acq", "g1.helium.3months_ip_75p.acq",
        "g1.100gb.3months_ip_85p.acq", "g1.200gb.3months_ip_85p.acq", "g1.2tb.3months_ip_85p.acq",
        "g1.20tb.12months_eft", "g1.30tb.12months_eft", "g1.youtube_premium_individual_add_on",
        "g1.2tb.3months_ip_90p.acq", "g1.2tb.3months_ip_80p", "g1.helium.3months_ip_90p.acq",
        "g1.helium.3months_ip_85p", "g1.100gb.3months_ip_75p", "g1.200gb.3months_ip_75p", "g1.20tb.v2",
        "g1.2tb.3months_ip_50p", "g1.helium.3months_ip_50p", "g1.helium.12months_ip_50p",
        "g1.play.helium.student", "g1.2tb.ai.12months_ip_90p", "g1.2tb.ai.12months_ip_75p",
        "g1.2tb.ai.3months_ip_90p.acq", "g1.2tb.ai.3months_ip_75p.acq", "g1.2tb.3months_ip_70p",
        "g1.helium.12months_ip_90p", "g1.2tb.ai.12months_eft.2", "g1.2tb.ai.12months_eft.3",
        "g1.2tb.ai.6months_eft.2", "g1.2tb.ai.6months_eft.3", "g1.30gb.1month_ip_95p.acq",
        "g1.100gb.1month_ip_95p.acq", "g1.200gb.1month_ip_95p.acq", "g1.2tb.1month_ip_95p.acq",
        "g1.2tb.ai.3months_ip_50p", "g1.2tb.ai.2months_ip_50p", "g1.2tb.ai.3months_eft",
        "g1.2tb.ai.annual.1y_ip_50p_ghostbusters", "g1.2tb.ai.annual.1year_ip_40p_alien", "g1.play.sapphire",
        "g1.2tb.3months_ip_50p.acq", "g1.30gb.3months_ip_50p.acq", "g1.100gb.1month_ip_50p",
        "g1.100gb.3months_ip_50p.acq", "g1.200gb.1month_ip_50p", "g1.200gb.3months_ip_50p.acq",
        "g1.2tb.ai.18months_eft", "g1.2tb.ai.15months_eft", "g1.2tb.ai.12months_eft",
        "g1.2tb.ai.4months_eft", "g1.2tb.ai.2months_eft", "g1.100gb.9months_eft", "g1.100gb.2months_eft",
    )

    private val newScanAll: List<String> get() = (newScan + planSpecProducts).distinct()

    private val newDiff = listOf(
        "g1.30tb.3months_ip_90p.acq", "g1.30tb.3months_ip_80p.acq", "g1.30tb.3months_ip_75p.acq", "g1.ai.ultra.3months_ip_80p.acq",
        "g1.ai.ultra.3months_ip_85p.acq", "g1.20tb.3months_ip_80p.acq", "g1.20tb.3months_ip_85p.acq", "g1.play.20tb.3months_ip_90p.acq",
        "g1.play.20tb.3months_ip_75p.acq", "g1.play.ai.pro.3months_ip_90p.acq", "g1.play.ai.pro.3months_ip_75p.acq", "g1.play.20tb.12month",
        "g1.play.30tb.12month", "g1.play.5tb.12month", "g1.play.ai.pro.12month", "g1.2tb.12months_eft",
        "g1.20tb.12months_eft", "g1.30tb.12months_eft", "g1.20tb.1month_eft", "g1.30tb.1month_eft",
        "g1.30gb.3months_ip_83p.acq", "g1.100gb.3months_ip_83p.acq", "g1.200gb.3months_ip_83p.acq", "g1.helium.3months_ip_83p.acq",
        "g1.100gb.subs_variant", "g1.200gb.subs_variant", "g1.2tb.ai.subs", "g1.2tb.ai.subs_variant.extra",
        "g1.play.2tb.ai.subs_variant", "g1.play.2tb.subs_variant", "g1.5tb.ai.subs_variant", "g1.30tb.ai.subs_variant",
        "g1.20tb.ai.subs_variant", "g1.ai.plus.subs_variant", "g1.ai.pro.subs_variant", "g1.ai.ultra.subs_variant",
        "g1.play", "g1.play.ai", "g1.play.pro", "g1.play.plus",
        "g1.play.home", "g1.play.health", "g1.play.ai.plus", "g1.play.ai.ultra",
        "g1.play.2tb", "g1.play.5tb", "g1.play.30tb", "g1.play.10tb",
        "g1.play.30gb", "g1.play.100gb", "g1.play.200gb", "g1.home_premium",
        "g1.health_premium", "g1.youtube_premium_family_add_on", "g1.30gb.lite", "g1.lite",
        "g1.student", "g1.trial", "g1.standard", "g1.promo",
        "g1.web", "g1.second", "g1.test", "g1.ultra",
        "g1.ultra.20tb", "g1.ultra.30tb", "g1.pro", "g1.plus",
        "g1.premium", "g1.ai.plus", "g1.ai.pro.annual", "g1.ai.ultra.annual",
        "g1.30gb", "g1.100gb", "g1.200gb", "g1.2tb",
        "g1.5tb", "g1.10tb", "g1.2tb.ai", "g1.20tb.ai",
        "g1.30tb.ai", "g1.5tb.ai",
    )

    private val ultraBases = listOf(
        "g1.20tb", "g1.20tb.v2", "g1.30tb", "g1.play.20tb",
        "g1.ai.pro", "g1.play.ai.pro", "g1.30tb.ai", "g1.20tb.ai",
        "g1.ai.ultra", "g1.play.ai.ultra",
    )

    private val ultraPct = listOf(
        "40p", "45p", "50p", "55p",
        "60p", "65p", "70p", "75p",
        "80p", "83p", "85p", "88p",
        "90p", "95p", "97p", "100p",
    )

    private val ultraNarrow = listOf(
        "3months",
    )

    private val ultraWide = listOf(
        "1months",
        "6months",
        "12months",
    )

    private val introBases = listOf(
        "g1.20tb", "g1.20tb.v2", "g1.30tb", "g1.ai.ultra",
        "g1.ai.pro", "g1.play.20tb", "g1.play.ai.pro", "g1.30tb.ai",
        "g1.20tb.ai",
    )

    private val introPeriods = listOf(
        "1months",
        "3months",
        "6months",
        "12months",
    )

    private val introPct = listOf(
        "70p", "75p", "80p", "83p",
        "85p", "88p", "90p", "95p",
        "97p", "98p", "99p", "100p",
    )

    private val blackFridayBases = listOf(
        "g1.20tb",
        "g1.20tb.v2",
        "g1.30tb",
        "g1.play.20tb",
        "g1.ai.pro",
        "g1.play.ai.pro",
        "g1.2tb",
        "g1.helium",
    )

    private val blackFridayPeriods = listOf(
        "1months",
        "3months",
        "6months",
        "12months",
    )

    private val blackFridayPct = listOf(
        "40p",
        "45p",
        "50p",
        "55p",
        "60p",
        "65p",
        "69p",
    )

    private val aiBases = listOf(
        "g1.2tb.ai.subs_variant", "g1.2tb.ai", "g1.2tb.subs_variant", "g1.2tb",
        "g1.5tb", "g1.5tb.ai", "g1.5tb.ai.subs_variant", "g1.10tb",
        "g1.20tb.ai", "g1.30tb.ai", "g1.play.2tb.ai", "g1.play.2tb.ai.subs_variant",
        "g1.play.5tb", "g1.play.2tb", "g1.ai.pro",
    )

    private val aiPeriods = listOf(
        "1months",
        "3months",
        "6months",
        "12months",
    )

    private val aiPct = listOf(
        "60p", "70p", "75p", "80p",
        "83p", "85p", "88p", "90p",
        "95p",
    )

    private val upgradeProbe = listOf(
        "g1.20tb", "g1.20tb.v2", "g1.play.20tb", "g1.ai.pro",
        "g1.play.ai.pro", "g1.ai.ultra", "g1.30tb", "g1.20tb.3months_ip_75p.acq",
        "g1.20tb.3months_ip_80p.acq", "g1.20tb.3months_ip_90p.acq", "g1.20tb.3months_ip_75p", "g1.20tb.3months_ip_80p",
        "g1.20tb.3months_ip_90p", "g1.ai.ultra.3months_ip_75p.acq", "g1.ai.ultra.3months_ip_90p.acq", "g1.30tb.3months_ip_75p.acq",
        "g1.30tb.3months_ip_90p.acq", "g1.20tb.ai", "g1.30tb.ai", "g1.play.20tb.12month",
        "g1.play.30tb.12month", "g1.play.ai.pro.12month", "g1.20tb.12months_eft", "g1.30tb.12months_eft",
        "g1.20tb.1month_eft", "g1.30tb.1month_eft", "g1.5tb", "g1.10tb",
        "g1.2tb.ai", "g1.2tb",
    )

    private fun priceMatrix(bases: List<String>, periods: List<String>, discounts: List<String>): List<String> = buildList {
        for (base in bases) {
            for (period in periods) {
                for (discount in discounts) {
                    val name = "$base.${period}_ip_$discount"
                    add("$name.acq")
                    add(name)
                }
            }
        }
    }.distinct()

    fun candidates(profile: Profile): List<String> = when (profile) {
        Profile.SWEEP -> buildList {
            for (size in sweepSizes) for (suffix in sweepSuffixes) add("g1.$size$suffix")
            addAll(sweepPlayExtra)
            for (size in listOf("2tb", "5tb", "10tb", "20tb", "30tb")) {
                for (period in listOf("1month", "3month", "6month", "12month")) {
                    add("g1.play.$size.$period")
                }
            }
            addAll(sweepAiExtra)
            addAll(sweepIosExtra)
            addAll(sweepAddons)
        }.distinct()

        Profile.NEW_SCAN -> newScan.distinct()

        Profile.NEW_SCAN_ALL -> newScanAll

        Profile.NEW_DIFF -> newDiff.distinct()

        Profile.ULTRA_NARROW -> priceMatrix(ultraBases, ultraNarrow, ultraPct)

        Profile.ULTRA_WIDE -> priceMatrix(ultraBases, ultraNarrow + ultraWide, ultraPct)

        Profile.INTRO_PRICE -> priceMatrix(introBases, introPeriods, introPct)

        Profile.BLACK_FRIDAY -> priceMatrix(blackFridayBases, blackFridayPeriods, blackFridayPct)

        Profile.AI_PRO -> priceMatrix(aiBases, aiPeriods, aiPct)

        Profile.UPGRADE_PROBE -> upgradeProbe.distinct()
    }
}
