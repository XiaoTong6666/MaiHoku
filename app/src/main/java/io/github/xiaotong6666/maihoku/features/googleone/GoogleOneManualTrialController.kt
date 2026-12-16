package io.github.xiaotong6666.maihoku.features.googleone

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import com.android.billingclient.api.BillingClient
import io.github.xiaotong6666.maihoku.R
import io.github.xiaotong6666.maihoku.features.googleone.billing.GoogleOneArchiveBundlePlanner
import io.github.xiaotong6666.maihoku.features.googleone.billing.GoogleOneOffer
import io.github.xiaotong6666.maihoku.features.googleone.billing.ManualTrialStageJournal
import io.github.xiaotong6666.maihoku.features.googleone.billing.ManualTrialStageObservation
import io.github.xiaotong6666.maihoku.hook.ModuleResources

/** One explicit user action per checkout; a later purchase query unlocks the next stage. */
internal class GoogleOneManualTrialController(
    private val host: GoogleOneSessionAccess,
    context: Context,
) {
    private val journal = ManualTrialStageJournal(context)

    fun show(activity: Activity, id: Int, offers: List<GoogleOneOffer>) {
        val billing = host.billing ?: return
        reconcile(billing, id, notify = false) { state ->
            if (state == ManualTrialStageObservation.State.EXPECTED_OBSERVED ||
                state == ManualTrialStageObservation.State.NO_PENDING
            ) {
                showCandidates(activity, id, offers)
            } else {
                showBlocked(activity, id, offers, state)
            }
        }
    }

    fun onHostResumed(billing: BillingClient, id: Int) {
        if (journal.pending() == null) return
        reconcile(billing, id, notify = true)
    }

    private fun reconcile(
        billing: BillingClient,
        id: Int,
        notify: Boolean,
        done: ((ManualTrialStageObservation.State) -> Unit)? = null,
    ) {
        val pending = journal.pending()
        if (pending == null) {
            done?.invoke(ManualTrialStageObservation.State.NO_PENDING)
            return
        }
        host.fetchPurchases(billing, id) { purchases ->
            val state = ManualTrialStageObservation.reconcile(
                pending,
                purchases.filter { it.packageName == GOOGLE_ONE_PACKAGE }.map {
                    ManualTrialStageObservation.Observation(
                        it.products.toSet(),
                        it.purchaseState,
                        it.isAcknowledged,
                        it.purchaseTime,
                    )
                },
            )
            journal.recordObservation(state)
            if (notify && state == ManualTrialStageObservation.State.EXPECTED_OBSERVED) {
                host.notice(R.string.googleone_manual_trial_stage_complete, pending.productId)
            }
            done?.invoke(state)
        }
    }

    private fun showCandidates(activity: Activity, id: Int, offers: List<GoogleOneOffer>) {
        val plan = GoogleOneArchiveBundlePlanner.trialPack(
            offers.map {
                GoogleOneArchiveBundlePlanner.Candidate(
                    it.product.productId,
                    it.details.offerToken.isNotBlank(),
                    it.phases,
                )
            },
            maxItems = offers.size.coerceAtLeast(1),
        )
        val completed = journal.completed().toSet()
        val candidates = plan.selectedIndices.map(offers::get)
            .filterNot { it.product.productId in completed }
        val stage = journal.completed().size + 1
        if (candidates.isEmpty()) {
            AlertDialog.Builder(activity)
                .setTitle(text(activity, R.string.googleone_manual_trial_title))
                .setMessage(text(activity, R.string.googleone_manual_trial_no_more))
                .setPositiveButton(text(activity, R.string.googleone_ok), null)
                .show()
            return
        }
        AlertDialog.Builder(activity)
            .setTitle(text(activity, R.string.googleone_manual_trial_stage_title, stage))
            .setMessage(text(activity, R.string.googleone_manual_trial_choose))
            .setItems(candidates.map { it.label(activity) }.toTypedArray()) { _, index ->
                confirmStage(activity, id, candidates[index], stage)
            }
            .setNegativeButton(text(activity, R.string.googleone_cancel), null)
            .show()
    }

    private fun confirmStage(activity: Activity, id: Int, offer: GoogleOneOffer, stage: Int) {
        AlertDialog.Builder(activity)
            .setTitle(text(activity, R.string.googleone_manual_trial_stage_title, stage))
            .setMessage(
                text(
                    activity,
                    R.string.googleone_manual_trial_confirm,
                    offer.product.productId,
                    host.describePhases(activity, offer.phases),
                ),
            )
            .setNegativeButton(text(activity, R.string.googleone_cancel), null)
            .setPositiveButton(text(activity, R.string.googleone_manual_trial_open_stage)) { _, _ ->
                val billing = host.billing ?: return@setPositiveButton
                host.fetchPurchases(billing, id) { before ->
                    val baseline = before.filter { it.packageName == GOOGLE_ONE_PACKAGE }.map {
                        ManualTrialStageObservation.Observation(
                            it.products.toSet(),
                            it.purchaseState,
                            it.isAcknowledged,
                            it.purchaseTime,
                        )
                    }
                    val baselineKeys = ManualTrialStageObservation.baselineKeys(baseline)
                    host.onActivity(id) { currentActivity ->
                        host.launchOfficialBilling(
                            currentActivity,
                            id,
                            offer,
                            onLaunchResult = { code ->
                                if (code == BillingClient.BillingResponseCode.OK &&
                                    journal.recordPending(offer.product.productId, baselineKeys)
                                ) {
                                    host.notice(R.string.googleone_manual_trial_waiting, offer.product.productId)
                                }
                            },
                        )
                    }
                }
            }
            .show()
    }

    private fun showBlocked(
        activity: Activity,
        id: Int,
        offers: List<GoogleOneOffer>,
        state: ManualTrialStageObservation.State,
    ) {
        val pending = journal.pending() ?: return showCandidates(activity, id, offers)
        AlertDialog.Builder(activity)
            .setTitle(text(activity, R.string.googleone_manual_trial_title))
            .setMessage(
                text(
                    activity,
                    R.string.googleone_manual_trial_pending,
                    pending.productId,
                    stateLabel(activity, state),
                ),
            )
            .setNegativeButton(text(activity, R.string.googleone_close), null)
            .setNeutralButton(text(activity, R.string.googleone_manual_trial_clear_attempt)) { _, _ ->
                AlertDialog.Builder(activity)
                    .setMessage(text(activity, R.string.googleone_manual_trial_clear_attempt_confirm))
                    .setNegativeButton(text(activity, R.string.googleone_cancel), null)
                    .setPositiveButton(text(activity, R.string.googleone_ok)) { _, _ ->
                        journal.clearPending()
                        showCandidates(activity, id, offers)
                    }
                    .show()
            }
            .setPositiveButton(text(activity, R.string.googleone_manual_trial_recheck)) { _, _ ->
                show(activity, id, offers)
            }
            .show()
    }

    private fun stateLabel(activity: Activity, state: ManualTrialStageObservation.State): String {
        val id = when (state) {
            ManualTrialStageObservation.State.NO_PENDING -> R.string.googleone_manual_trial_state_none
            ManualTrialStageObservation.State.WAITING -> R.string.googleone_manual_trial_state_waiting
            ManualTrialStageObservation.State.EXPECTED_OBSERVED -> R.string.googleone_manual_trial_state_expected
            ManualTrialStageObservation.State.EXISTING_MATCH -> R.string.googleone_manual_trial_state_existing
            ManualTrialStageObservation.State.UNACKNOWLEDGED -> R.string.googleone_manual_trial_state_unacknowledged
            ManualTrialStageObservation.State.TIMED_OUT -> R.string.googleone_manual_trial_state_timeout
            ManualTrialStageObservation.State.AMBIGUOUS -> R.string.googleone_manual_trial_state_ambiguous
        }
        return text(activity, id)
    }

    private fun text(activity: Activity, id: Int, vararg args: Any) = ModuleResources.text(activity, id, *args)

    private companion object {
        const val GOOGLE_ONE_PACKAGE = "com.google.android.apps.subscriptions.red"
    }
}
