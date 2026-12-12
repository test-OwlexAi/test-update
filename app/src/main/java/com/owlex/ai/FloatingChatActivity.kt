package com.owlex.ai

import android.content.Intent

/**
 * The conversation opened from Owly's chat head: the app in a card floating over the app
 * the user was in. A tap outside it, or on the head again, puts it away.
 */
class FloatingChatActivity : MainActivity() {
    override val inBubble: Boolean get() = true
    override val floatingWindow: Boolean get() = true

    override fun onStart() {
        super.onStart()
        current = this
    }

    override fun onStop() {
        super.onStop()
        if (current === this) current = null
        // The head goes back to where it was before the conversation opened.
        com.owlex.ai.background.ChatHead.dock(this, false)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
    }

    companion object {
        /** The one on screen, so a tap on the head can put it away. */
        @Volatile var current: FloatingChatActivity? = null
    }
}
