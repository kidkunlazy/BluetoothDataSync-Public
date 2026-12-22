package com.example.bluetoothdatasync

import android.view.View
import android.view.ViewGroup
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.example.bluetoothdatasync.databinding.ScreenBinding

fun AppCompatActivity.showScreen(content: (ViewGroup) -> View) {
    enableEdgeToEdge()
    val screen = ScreenBinding.inflate(layoutInflater)
    screen.body.addView(content(screen.body))
    ViewCompat.setOnApplyWindowInsetsListener(screen.root) { view, insets ->
        val edges = insets.getInsets(WindowInsetsCompat.Type.systemBars() or
            WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
        view.setPadding(edges.left, edges.top, edges.right, edges.bottom)
        insets
    }
    setContentView(screen.root)
    setSupportActionBar(screen.toolbar)
}
