package com.breasyclick.ads

import android.app.Activity
import com.breasyclick.service.AdGate
import com.google.android.gms.ads.AdError
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.FullScreenContentCallback
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.rewarded.RewardedAd
import com.google.android.gms.ads.rewarded.RewardedAdLoadCallback
import timber.log.Timber

/**
 * MVP: recompensa client-side (onUserEarnedReward). SSV é fase 2 quando houver backend.
 * Gate AD_PLAYING pausa gestos durante exibição.
 */
class RewardedAdManager(private val activity: Activity) {
    private var ad: RewardedAd? = null

    fun preload() {
        RewardedAd.load(
            activity,
            AD_UNIT,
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

    fun show(onReward: () -> Unit, onUnavailable: (String) -> Unit) {
        val current = ad ?: run {
            onUnavailable("Anúncio ainda carregando. Tente em instantes.")
            preload()
            return
        }

        AdGate.playing = true
        current.fullScreenContentCallback = object : FullScreenContentCallback() {
            override fun onAdDismissedFullScreenContent() {
                AdGate.playing = false
                ad = null
                preload()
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
            onReward()
        }
    }

    companion object {
        // TODO: substituir pelo Ad Unit ID real do AdMob
        const val AD_UNIT = "ca-app-pub-3940256099942544/5224354917" // Google test rewarded
    }
}
