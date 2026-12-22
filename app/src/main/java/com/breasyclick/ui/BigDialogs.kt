package com.breasyclick.ui

import android.app.Activity
import android.graphics.Typeface
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import com.breasyclick.R

/**
 * Diálogos modernos, legíveis e com alto contraste para o app.
 */
object BigDialogs {

    data class Choice(
        val title: String,
        val subtitle: String? = null,
        val action: () -> Unit
    )

    fun choices(activity: Activity, title: String, choices: List<Choice>): AlertDialog {
        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(activity, 16), dp(activity, 12), dp(activity, 16), dp(activity, 8))
        }

        val scroll = ScrollView(activity).apply {
            isVerticalScrollBarEnabled = true
            addView(container)
        }

        val dialog = AlertDialog.Builder(activity)
            .setTitle(title)
            .setView(scroll)
            .setNegativeButton("Cancelar", null)
            .create()

        choices.forEach { choice ->
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = ContextCompat.getDrawable(activity, R.drawable.bg_choice_row)
                isClickable = true
                isFocusable = true
                minimumHeight = dp(activity, 56)
                setPadding(dp(activity, 16), dp(activity, 12), dp(activity, 14), dp(activity, 12))
                setOnClickListener {
                    dialog.dismiss()
                    choice.action()
                }
            }

            val textCol = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
            }

            val titleView = TextView(activity).apply {
                text = choice.title
                textSize = 15.5f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(ContextCompat.getColor(activity, R.color.text_primary))
            }
            textCol.addView(titleView, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

            if (!choice.subtitle.isNullOrBlank()) {
                val subView = TextView(activity).apply {
                    text = choice.subtitle
                    textSize = 13f
                    setTextColor(ContextCompat.getColor(activity, R.color.text_secondary))
                    setPadding(0, dp(activity, 2), 0, 0)
                }
                textCol.addView(subView, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            }

            row.addView(
                textCol,
                LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
            )

            val chevron = TextView(activity).apply {
                text = "›"
                textSize = 22f
                setTextColor(ContextCompat.getColor(activity, R.color.text_muted))
                setPadding(dp(activity, 10), 0, 0, 0)
            }
            row.addView(chevron, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))

            container.addView(
                row,
                LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                    bottomMargin = dp(activity, 8)
                }
            )
        }
        return dialog
    }

    fun promptText(
        activity: Activity,
        title: String,
        hint: String,
        initial: String = "",
        allowEmpty: Boolean = false,
        onOk: (String) -> Unit
    ): AlertDialog {
        val input = styledInput(activity, hint, initial).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        }
        val wrapper = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(activity, 20), dp(activity, 10), dp(activity, 20), dp(activity, 4))
            addView(input, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }

        val dialog = AlertDialog.Builder(activity)
            .setTitle(title)
            .setView(wrapper)
            .setPositiveButton("OK", null)
            .setNegativeButton("Cancelar", null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val value = input.text?.toString()?.trim().orEmpty()
                if (value.isEmpty() && !allowEmpty) {
                    input.error = "Digite um valor"
                    return@setOnClickListener
                }
                dialog.dismiss()
                onOk(value)
            }
        }
        return dialog
    }

    fun promptNumber(
        activity: Activity,
        title: String,
        hint: String,
        initial: Long,
        onOk: (Long) -> Unit
    ): AlertDialog {
        val input = styledInput(activity, hint, initial.toString()).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
        }
        val wrapper = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(activity, 20), dp(activity, 10), dp(activity, 20), dp(activity, 4))
            addView(input, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }

        val dialog = AlertDialog.Builder(activity)
            .setTitle(title)
            .setView(wrapper)
            .setPositiveButton("OK", null)
            .setNegativeButton("Cancelar", null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val value = input.text?.toString()?.toLongOrNull()
                if (value == null || value < 0) {
                    input.error = "Digite um número válido"
                    return@setOnClickListener
                }
                dialog.dismiss()
                onOk(value)
            }
        }
        return dialog
    }

    fun confirm(
        activity: Activity,
        title: String,
        message: String,
        confirmLabel: String,
        onConfirm: () -> Unit
    ): AlertDialog {
        return AlertDialog.Builder(activity)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton(confirmLabel) { _, _ -> onConfirm() }
            .setNegativeButton("Cancelar", null)
            .create()
    }

    fun styledInput(activity: Activity, hint: String, initial: String): EditText =
        EditText(activity).apply {
            this.hint = hint
            setText(initial)
            textSize = 15.5f
            setTextColor(ContextCompat.getColor(activity, R.color.text_primary))
            setHintTextColor(ContextCompat.getColor(activity, R.color.text_muted))
            background = ContextCompat.getDrawable(activity, R.drawable.bg_input)
            minHeight = dp(activity, 48)
            setPadding(dp(activity, 14), dp(activity, 10), dp(activity, 14), dp(activity, 10))
        }

    fun toast(activity: Activity, message: String) {
        Toast.makeText(activity, message, Toast.LENGTH_LONG).show()
    }

    fun dp(activity: Activity, value: Int): Int =
        (value * activity.resources.displayMetrics.density).toInt()
}
