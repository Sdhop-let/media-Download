package com.ep.donwnloader

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 无感分享中转：X / Instagram / Bluesky 点「分享」选本应用时落地到这里。 */
class ShareReceiverActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.init(this)
        handleIntent(intent)
    }

    private fun finishWithoutAnimation() {
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    private fun handleIntent(intent: Intent?) {
        val action = intent?.action
        if (action != Intent.ACTION_SEND && action != Intent.ACTION_SEND_MULTIPLE) {
            finishWithoutAnimation()
            return
        }
        val texts = if (action == Intent.ACTION_SEND_MULTIPLE) {
            intent.getStringArrayListExtra(Intent.EXTRA_TEXT).orEmpty()
        } else listOfNotNull(
            intent.getStringExtra(Intent.EXTRA_TEXT)?.takeIf { it.isNotBlank() }
                ?: intent.getStringExtra(Intent.EXTRA_SUBJECT)?.takeIf { it.isNotBlank() })
        if (texts.none { it.isNotBlank() }) {
            finishWithoutAnimation()
            return
        }

        // t.co resolution is network I/O; parse on IO and only launch the main UI for unsupported text.
        Store.scope.launch(Dispatchers.IO) {
            val collected = mutableListOf<String>()
            for (text in texts.take(50)) {
                collected.addAll(ShareIn.extractLinks(text))
                if (collected.size >= 20) break
            }
            val links = collected.distinct().take(20)
            if (links.isNotEmpty()) {
                Store.tasks.handleSharePayload(texts, links)
                withContext(Dispatchers.Main) { finishWithoutAnimation() }
            } else {
                Store.tasks.handleSharePayload(texts, emptyList())
                withContext(Dispatchers.Main) {
                    startActivity(Intent(this@ShareReceiverActivity, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    finishWithoutAnimation()
                }
            }
        }
    }
}
