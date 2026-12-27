package it.x8k.brezza

import android.app.Activity
import android.os.Bundle
import android.widget.TextView

class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(TextView(this).apply {
            text = AppInfo.displayName
            textSize = 24f
            setPadding(32, 32, 32, 32)
        })
    }
}
