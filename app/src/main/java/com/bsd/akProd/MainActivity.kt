package com.bsd.akProd

import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import com.bsd.akProd.databinding.ActivityMainBinding

class MainActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val user = intent.getStringExtra("empNo").orEmpty()
        val name = intent.getStringExtra("empName").orEmpty()
        if (user.isBlank()) {
            finish(); return
        }

        val binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.root.findViewById<android.widget.TextView>(R.id.TextView11).text =
            "작업자: $user $name   ·   버전 v${BuildConfig.VERSION_NAME}"
        // 사내 업데이트: a newer APK on the server is offered after login; tapping the version line checks again.
        binding.root.findViewById<android.widget.TextView>(R.id.TextView11).setOnClickListener { AppUpdate.check(this, quiet = false) }
        if (savedInstanceState == null) AppUpdate.check(this, quiet = true)
        // Photos kept on this device before the DB table existed, or after a failed upload, go up now.
        CaptureOriginals.uploadPending(filesDir, user)
        // 공정일지 saved on this tablet go to the server: every 15 minutes in batch, and once now in the background.
        JournalSync.schedule(applicationContext)
        Thread { runCatching { JournalSync.push(applicationContext, interactive = true) } }.start()

        fun open(target: Class<*>, history: Boolean = false, screenType: String = "") {
            startActivity(Intent(this, target).apply {
                putExtra("empNo", user)
                putExtra("empName", name)
                putExtra("fromMenu", history)
                putExtra("screenType", screenType)
            })
        }
        binding.btnCpvcJournal.setOnClickListener {
            open(CpvcJournalActivity::class.java, screenType = CpvcJournalActivity.SCREEN_ENTRY)
        }
        binding.btnCpvcJournalList.setOnClickListener {
            open(CpvcJournalActivity::class.java, screenType = CpvcJournalActivity.SCREEN_LIST)
        }
        binding.btnLogout.setOnClickListener { finish() }
        binding.button4.setOnClickListener { finishAffinity() }
    }
}
