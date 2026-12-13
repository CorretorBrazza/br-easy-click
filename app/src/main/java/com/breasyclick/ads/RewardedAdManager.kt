package com.breasyclick.ads

import android.app.Activity
import com.breasyclick.BuildConfig
import com.breasyclick.service.AdGate
import com.google.android.gms.ads.AdError
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.FullScreenContentCallback
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.rewarded.RewardedAd
import com.google.android.gms.ads.rewarded.RewardedAdLoadCallback
import timber.log.Timber

/**
 * Recompensa client-side (onUserEarnedReward). SSV é fase 2 quando houver backend.
 * O gate [AdGate] pausa os gestos durante a exibição e a rotina só é executada após
 * o anúncio ser fechado, via [onClosed].
 */
class RewardedAdManager(private val activity: Activity) {
    private var ad: RewardedAd? = null

    fun preload() {
        RewardedAd.load(
            activity,
            BuildConfig.ADMOB_REWARDED_UNIT_ID,
            AdRequest.Builder().build(),
            object : RewardedAdLoadCallback() {
                override fun onAdLoaded(loaded: RewardedAd) {
                    ad = loaded
                    Timber.i("Rewarded ad carregado")
                }

                override fun onAdFailedToLoad(error: LoadAdError) {
                    ad = null
                    Timber.w("Rewarded ad falhou ao carregar: %s", error.message)
                }
            }
        )
    }

    /**
     * Exibe o anúncio. [onReward] é chamado quando a recompensa é confirmada e
     * [onClosed] quando o usuário fecha o anúncio, informando se a recompensa foi ganha.
     */
    fun show(
        onReward: () -> Unit,
        onClosed: (earned: Boolean) -> Unit,
        onUnavailable: (String) -> Unit
    ) {
        val current = ad ?: run {
            onUnavailable("Anúncio ainda carregando. Tente em instantes.")
            preload()
            return
        }

        var earned = false
        AdGate.playing = true
        current.fullScreenContentCallback = object : FullScreenContentCallback() {
            override fun onAdDismissedFullScreenContent() {
                AdGate.playing = false
                ad = null
                preload()
                onClosed(earned)
            }

            override fun onAdFailedToShowFullScreenContent(error: AdError) {
                AdGate.playing = false
                ad = null
                preload()
                onUnavailable(error.message ?: "Falha ao exibir anúncio")
            }
        }

        current.show(activity) {
            // MVP: client-side reward. Fase 2: validar por SSV no backend.
            earned = true
            onReward()
        }
    }
}
