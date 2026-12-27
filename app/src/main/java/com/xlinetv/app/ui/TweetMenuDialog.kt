package com.xlinetv.app.ui

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.LayoutInflater
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.widget.ImageView
import android.widget.TextView
import androidx.annotation.DrawableRes
import com.xlinetv.app.R

/**
 * High-contrast dark TV action dialog shown on long-press OK for Feed & Search cards.
 */
object TweetMenuDialog {

    fun show(
        context: Context,
        @DrawableRes primaryIconRes: Int,
        primaryLabel: String,
        headerLabel: String = "更多操作",
        primaryDesc: String = "",
        onPrimaryClick: () -> Unit,
        onTranslateClick: () -> Unit
    ) {
        val dialog = Dialog(context)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val view = LayoutInflater.from(context).inflate(R.layout.dialog_tweet_menu, null)
        dialog.setContentView(view)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(0.72f)
        }

        val tvHeader = view.findViewById<TextView>(R.id.tvMenuHeader)
        val btnPrimary = view.findViewById<View>(R.id.btnMenuPrimary)
        val ivPrimary = view.findViewById<ImageView>(R.id.ivMenuPrimary)
        val tvPrimary = view.findViewById<TextView>(R.id.tvMenuPrimary)
        val tvPrimaryDesc = view.findViewById<TextView>(R.id.tvMenuPrimaryDesc)
        val btnTranslate = view.findViewById<View>(R.id.btnMenuTranslate)

        tvHeader.text = headerLabel.ifBlank { "更多操作" }
        ivPrimary.setImageResource(primaryIconRes)
        tvPrimary.text = primaryLabel
        if (primaryDesc.isNotBlank()) {
            tvPrimaryDesc.visibility = View.VISIBLE
            tvPrimaryDesc.text = primaryDesc
        } else {
            tvPrimaryDesc.visibility = View.GONE
        }

        btnPrimary.setOnClickListener {
            dialog.dismiss()
            onPrimaryClick()
        }
        btnTranslate.setOnClickListener {
            dialog.dismiss()
            onTranslateClick()
        }

        dialog.show()
        btnPrimary.post { btnPrimary.requestFocus() }
    }
}
