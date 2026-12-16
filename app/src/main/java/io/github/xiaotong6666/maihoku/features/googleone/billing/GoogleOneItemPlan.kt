package io.github.xiaotong6666.maihoku.features.googleone.billing

import com.android.billingclient.api.BillingFlowParams

/** Multi-item subscription planning with explicit handling for previous products. */
internal object GoogleOneItemPlan {
    const val BASE = "g1.30gb"
    const val ADDON = "g1.workspace_addon"
    const val ULTRA = "g1.ai.pro"

    sealed interface Action {
        data class Add(val productId: String) : Action
        data class Keep(val productId: String) : Action
        data class Replace(val oldProductId: String, val productId: String, val mode: Int) : Action
        data class Remove(val productId: String) : Action
    }

    data class Entry(val productId: String, val oldProductId: String?, val mode: Int?, val requiresOffer: Boolean)
    data class Plan(val oldProducts: Set<String>, val newProducts: Set<String>, val entries: List<Entry>, val removed: Set<String>)

    fun compile(old: Set<String>, actions: List<Action>): Plan {
        require(actions.isNotEmpty()) { "No changes specified" }
        val covered = mutableSetOf<String>()
        val entries = ArrayList<Entry>()
        val removed = mutableSetOf<String>()
        val keepMode = BillingFlowParams.ProductDetailsParams.SubscriptionProductReplacementParams.ReplacementMode.KEEP_EXISTING
        for (action in actions) {
            when (action) {
                is Action.Add -> {
                    require(action.productId.isNotBlank() && action.productId !in old) { "New item already belongs to old purchase" }
                    entries.add(Entry(action.productId, null, null, true))
                }

                is Action.Keep -> {
                    require(action.productId in old && covered.add(action.productId)) { "Unknown or repeated old product" }
                    entries.add(Entry(action.productId, action.productId, keepMode, false))
                }

                is Action.Replace -> {
                    require(action.oldProductId in old && covered.add(action.oldProductId)) { "Unknown or repeated old product" }
                    require(action.productId != action.oldProductId) { "Replacing an unchanged item must use KEEP_EXISTING" }
                    require(action.mode != keepMode) { "KEEP_EXISTING requires the same old and new product" }
                    entries.add(Entry(action.productId, action.oldProductId, action.mode, true))
                }

                is Action.Remove -> {
                    require(action.productId in old && covered.add(action.productId)) { "Unknown or repeated old product" }
                    removed.add(action.productId)
                }
            }
        }
        require(covered == old) { "Some old products have no explicit keep/replace/remove action" }
        require(entries.isNotEmpty() && entries.size <= 5) { "Cart must have 1–5 items" }
        require(entries.map { it.productId }.distinct().size == entries.size) { "Duplicate target products" }
        return Plan(old, entries.mapTo(linkedSetOf()) { it.productId }, entries, removed)
    }

    enum class Stage { INITIAL, ADD_ULTRA, STRIP_BASE, FINISHED, UNSUPPORTED }
    data class StagePreview(val stage: Stage, val plan: Plan?, val nextExpected: Set<String>)

    /** The three stages from the archived Plan A research. No automatic checkout is performed. */
    fun planNext(current: Set<String>): StagePreview = when (current) {
        emptySet<String>() -> {
            val plan = compile(emptySet(), listOf(Action.Add(BASE), Action.Add(ADDON)))
            StagePreview(Stage.INITIAL, plan, plan.newProducts)
        }

        setOf(BASE, ADDON) -> {
            val plan = compile(
                current,
                listOf(
                    Action.Keep(BASE),
                    Action.Replace(
                        ADDON,
                        ULTRA,
                        BillingFlowParams.ProductDetailsParams.SubscriptionProductReplacementParams.ReplacementMode.WITHOUT_PRORATION,
                    ),
                ),
            )
            StagePreview(Stage.ADD_ULTRA, plan, plan.newProducts)
        }

        setOf(BASE, ULTRA) -> {
            val plan = compile(current, listOf(Action.Remove(BASE), Action.Keep(ULTRA)))
            StagePreview(Stage.STRIP_BASE, plan, plan.newProducts)
        }

        setOf(ULTRA) -> StagePreview(Stage.FINISHED, null, current)

        else -> StagePreview(Stage.UNSUPPORTED, null, current)
    }
}
