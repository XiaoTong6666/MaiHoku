package io.github.xiaotong6666.maihoku.features.googleone.catalog

/** Generates candidates from Google One's observed and historical SKU formats. */
internal object GoogleOneSkuDiscovery {
    enum class Family { OBSERVED, ARCHIVE, FREE_TRIAL, INTRO_PRICE, MIXED }
    enum class ScanPreset {
        OBSERVED,
        RESEARCH_ARCHIVE,
        FREE_TRIAL,
        DISCOUNT,
        AI_ULTRA,
        MIXED,
    }

    val paidPresets = listOf(
        "g1.2tb.ai.12months_ip_90p",
        "g1.2tb.ai.3months_ip_90p.acq",
        "g1.2tb.ai.1month_ip_95p.acq",
    )

    private val tiers = listOf(
        "2tb.ai", "play.2tb.ai", "2tb.ai.subs_variant", "5tb.ai", "ai.pro",
        "20tb", "20tb.ai", "20tb.ai.subs_variant", "20tb.v2",
        "30tb", "30tb.ai", "30tb.ai.subs_variant", "30tb.v2",
        "ai.ultra", "ai.ultra.subs_variant", "ultra", "ultra.subs_variant",
        "play.20tb", "play.30tb", "play.ai.ultra", "play.ai.pro",
        "30gb", "100gb", "200gb", "helium", "play.helium", "2tb", "5tb", "10tb",
        "30gb.annual", "100gb.annual", "200gb.annual", "2tb.annual", "helium.annual",
    )
    private val periods = listOf(
        "1month", "2months", "3months", "4months", "6months", "9months",
        "12months", "15months", "18months", "24months",
        "1mo", "3mo", "6mo", "12mo", "1year",
        "30days", "90days", "180days", "365days", "540days", "730days",
    )
    private val discountPeriods = listOf(
        "1month",
        "2months",
        "3months",
        "6months",
        "9months",
        "12months",
        "18months",
        "24months",
    )
    private val discounts = listOf(40, 50, 55, 60, 65, 70, 75, 80, 83, 85, 88, 90, 92, 95, 97, 98, 99)
    private val paidSuffixes = listOf("", ".acq", ".wb", ".sep")

    private val fixedPriceTiers = listOf("100gb", "200gb", "2tb", "30gb")
    private val fixedPrices = listOf("0.49", "0.99", "1.49", "2.49", "4.99")

    private val priorityTiers = listOf("ai.ultra", "ai.pro", "play.20tb", "play.ai.pro", "20tb", "30tb")
    private val priorityDiscounts = listOf(75, 80, 85, 90)

    private fun priorityFreeCandidates() = sequence {
        for (tier in priorityTiers) {
            val root = "g1.$tier"
            yield(root)
            yield("$root.annual")
            yield("$root.1month_eft")
            yield("$root.1month_eft.acq")
            yield("$root.12months_eft")
        }
    }

    private fun priorityPaidCandidates() = sequence {
        for (tier in priorityTiers) {
            for (discount in priorityDiscounts) {
                yield("g1.$tier.3months_ip_${discount}p.acq")
            }
        }
    }

    private fun freeCandidates() = sequence {
        for (tier in tiers) {
            for (period in periods) {
                val root = "g1.$tier."
                yield(root + period + "_eft")
                yield(root + period + "_eft.acq")
                yield(root + period + "_trial")
                yield(root + period + "_free")
                yield(root + period + "_intro")
                yield(root + period + "_promo")
                yield(root + period)
                yield(root + period + ".acq")
                yield(root + period + ".wb")
                yield(root + "eft_" + period)
                yield(root + "trial_" + period)
            }
        }
    }

    private fun paidCandidates() = sequence {
        for (tier in tiers) {
            for (period in discountPeriods) {
                for (discount in discounts) {
                    val root = "g1.$tier.${period}_ip_${discount}p"
                    for (suffix in paidSuffixes) yield(root + suffix)
                }
            }
        }
        for (tier in fixedPriceTiers) {
            for (period in listOf("1month", "3months", "6months", "12months")) {
                for (price in fixedPrices) yield("g1.$tier.${period}_ip.$price")
            }
        }
    }

    fun candidates(family: Family): List<String> {
        val known = GoogleOneSkuCatalog.defaultProducts.asSequence()
        val presets = paidPresets.asSequence()
        val observed = GoogleOneObservedSkus.productIds.asSequence()
        val archive = GoogleOneSkuCatalog.archiveCandidates.asSequence()
        return when (family) {
            Family.OBSERVED -> known + observed + presets
            Family.ARCHIVE -> known + archive + observed
            Family.FREE_TRIAL -> known + priorityFreeCandidates() + archive.filter { "_ip" !in it } + observed.filter { "_ip" !in it } + freeCandidates()
            Family.INTRO_PRICE -> known + priorityPaidCandidates() + archive.filter { "_ip" in it || "_eft" !in it } + observed.filter { "_ip" in it || "_eft" !in it } + presets + paidCandidates()
            Family.MIXED -> known + priorityFreeCandidates() + priorityPaidCandidates() + archive + observed + presets + freeCandidates() + paidCandidates()
        }.distinct().toList()
    }

    /**
     * User-facing scan groups. Historical research vectors stay in Kotlin and are folded
     * into the matching functional group instead of being exposed as a second scanner UI.
     */
    fun candidates(preset: ScanPreset): List<String> = when (preset) {
        ScanPreset.OBSERVED -> candidates(Family.OBSERVED)

        ScanPreset.RESEARCH_ARCHIVE -> merge(
            candidates(Family.ARCHIVE),
            ArchiveSkuProfiles.candidates(ArchiveSkuProfiles.Profile.SWEEP),
            ArchiveSkuProfiles.candidates(ArchiveSkuProfiles.Profile.NEW_SCAN),
            ArchiveSkuProfiles.candidates(ArchiveSkuProfiles.Profile.NEW_SCAN_ALL),
            ArchiveSkuProfiles.candidates(ArchiveSkuProfiles.Profile.NEW_DIFF),
        )

        ScanPreset.FREE_TRIAL -> candidates(Family.FREE_TRIAL)

        ScanPreset.DISCOUNT -> merge(
            candidates(Family.INTRO_PRICE),
            ArchiveSkuProfiles.candidates(ArchiveSkuProfiles.Profile.INTRO_PRICE),
            ArchiveSkuProfiles.candidates(ArchiveSkuProfiles.Profile.BLACK_FRIDAY),
        )

        ScanPreset.AI_ULTRA -> merge(
            ArchiveSkuProfiles.candidates(ArchiveSkuProfiles.Profile.ULTRA_NARROW),
            ArchiveSkuProfiles.candidates(ArchiveSkuProfiles.Profile.ULTRA_WIDE),
            ArchiveSkuProfiles.candidates(ArchiveSkuProfiles.Profile.AI_PRO),
            ArchiveSkuProfiles.candidates(ArchiveSkuProfiles.Profile.UPGRADE_PROBE),
        )

        ScanPreset.MIXED -> merge(
            candidates(ScanPreset.OBSERVED),
            candidates(ScanPreset.RESEARCH_ARCHIVE),
            candidates(ScanPreset.FREE_TRIAL),
            candidates(ScanPreset.DISCOUNT),
            candidates(ScanPreset.AI_ULTRA),
        )
    }

    fun highlightAnyFreePhase(preset: ScanPreset?): Boolean = preset == ScanPreset.DISCOUNT

    private fun merge(vararg groups: List<String>): List<String> = groups.asSequence().flatten().distinct().toList()
}
