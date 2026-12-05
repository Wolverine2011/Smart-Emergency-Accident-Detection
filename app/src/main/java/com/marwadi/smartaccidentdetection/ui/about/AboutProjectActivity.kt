package com.marwadi.smartaccidentdetection.ui.about

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import com.marwadi.smartaccidentdetection.databinding.ActivityAboutProjectBinding

class AboutProjectActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAboutProjectBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityAboutProjectBinding.inflate(layoutInflater)
        setContentView(binding.root)

        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.title = "About Project"
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }
}
