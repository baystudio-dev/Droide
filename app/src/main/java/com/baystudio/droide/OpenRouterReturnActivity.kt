package com.baystudio.droide

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import com.baystudio.droide.core.OpenRouterLoopback

/** Bring the existing task forward. OAuth exchange happens only on the private loopback listener. */
class OpenRouterReturnActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent?.action == Intent.ACTION_VIEW && OpenRouterLoopback.claimReturn(intent.dataString.orEmpty())) {
            startActivity(Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        }
        finish()
    }
}
