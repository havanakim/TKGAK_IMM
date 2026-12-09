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
            "작업자: $user $name"
        // Photos kept on this device before the DB table existed, or after a failed upload, go up now.
        CaptureOriginals.uploadPending(filesDir, user)

        fun open(target: Class<*>, history: Boolean = false, screenType: String = "") {
            startActivity(Intent(this, target).apply {
                putExtra("empNo", user)
                putExtra("empName", name)
                putExtra("fromMenu", history)
                putExtra("screenType", screenType)
            })
        }
        binding.btnPbInjection.setOnClickListener {
            open(Cp14Activity::class.java, screenType = Cp14TableReader.PB_INJECTION)
        }
        binding.btnPbMetering.setOnClickListener {
            open(Cp14Activity::class.java, screenType = Cp14TableReader.PB_METERING)
        }
        binding.btnPbInjectionHistory.setOnClickListener {
            open(Cp14HistoryActivity::class.java, true, Cp14TableReader.PB_INJECTION)
        }
        binding.btnPbMeteringHistory.setOnClickListener {
            open(Cp14HistoryActivity::class.java, true, Cp14TableReader.PB_METERING)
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
