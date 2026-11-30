package com.ankibackground.session

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.ankibackground.App

class BecomingNoisyReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == android.media.AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
            (context.applicationContext as? App)?.graph?.engine?.onHeadphonesUnplugged()
        }
    }
}
