package com.nacly.handset.bridge

/**
 * One key event for the pad's OP_SEQ sequencer.
 *
 * Copied from SecretPad's Deck.kt, which is where the pad app defines the wire
 * type. Only the fields and the Kind enum travel: `describe()` there is a UI
 * label helper that needs the pad app's key-name table, and this app never
 * sends sequences, only text.
 */
data class KeyEvent(
    val type: Kind,
    val mod: Int = 0,
    val key: Int = 0,
    val ms: Long = 0,
) {
    enum class Kind { DOWN, UP, TAP, WAIT }
}
