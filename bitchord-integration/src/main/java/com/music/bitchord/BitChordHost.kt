package com.music.bitchord

import android.content.Context
import android.view.View
import androidx.compose.ui.platform.ComposeView

object BitChordHost {
    @JvmStatic
    fun create(context: Context): View {
        return ComposeView(context).apply {
            setContent {
                BitChordEmbeddedScreen()
            }
        }
    }
}
