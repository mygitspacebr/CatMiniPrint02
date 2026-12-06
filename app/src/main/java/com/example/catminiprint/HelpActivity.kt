package com.example.catminiprint

import android.os.Bundle
import android.widget.ImageButton
import androidx.appcompat.app.AppCompatActivity

/** Tela de ajuda: explica todas as funções do app e como usá-las. */
class HelpActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_help)
        findViewById<ImageButton>(R.id.btnBack).setOnClickListener { finish() }
    }
}
