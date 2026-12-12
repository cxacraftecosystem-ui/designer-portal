package com.designprototype.workshop.ui

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow

private class SentTexts {
    val pending = mutableListOf<String>()
}

@Composable
fun rememberSyncedTextFieldState(value: String, onValueChange: (String) -> Unit): TextFieldState {
    val state = rememberTextFieldState(value)
    val sent = remember { SentTexts() }
    val latestValue by rememberUpdatedState(value)
    val latestOnValueChange by rememberUpdatedState(onValueChange)
    LaunchedEffect(state, value) {
        val echoed = sent.pending.indexOf(value)
        if (echoed >= 0) {
            sent.pending.subList(0, echoed + 1).clear()
        } else {
            sent.pending.clear()
            if (state.text.toString() != value) state.setTextAndPlaceCursorAtEnd(value)
        }
    }
    LaunchedEffect(state) {
        snapshotFlow { state.text.toString() }.collect { text ->
            if (text != latestValue) {
                sent.pending += text
                latestOnValueChange(text)
            }
        }
    }
    return state
}
