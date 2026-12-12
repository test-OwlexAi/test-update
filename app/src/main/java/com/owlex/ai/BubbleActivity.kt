package com.owlex.ai

/** The app inside Owly's floating bubble: the same screens, opened on the last conversation. */
class BubbleActivity : MainActivity() {
    override val inBubble: Boolean get() = true
}
