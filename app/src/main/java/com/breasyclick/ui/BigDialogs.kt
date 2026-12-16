package com.breasyclick.ui

import android.app.Activity
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog

/**
 * Diálogos com botões grandes e texto legível (público 50+).
 * Substitui as cadeias de `AlertDialog.setItems` com fonte pequena.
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
            setPadding(dp(activity, 16), dp(activity, 8), dp(activity, 16), dp(activity, 8))
        }

        // ScrollView permite listas longas (ex.: escolher app) sem estourar a tela.
        val scroll = ScrollView(activity).apply { addView(container) }

        val dialog = AlertDialog.Builder(activity)
            .setTitle(title)
            .setView(scroll)
            .setNegativeButton("Cancelar", null)
            .create()

        choices.forEach { choice ->
            val button = Button(activity).apply {
                text = listOfNotNull(choice.title, choice.subtitle).joinToString("\n")
                textSize = 18f
                isAllCaps = false
                isSingleLine = false
                maxLines = 2
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                minHeight = dp(activity, 60)
                setPadding(dp(activity, 16), dp(activity, 8), dp(activity, 16), dp(activity, 8))
                setOnClickListener {
                    dialog.dismiss()
                    choice.action()
                }
            }
            container.addView(
                button,
                LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                    bottomMargin = dp(activity, 6)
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
        val input = EditText(activity).apply {
            this.hint = hint
            setText(initial)
            textSize = 20f
            minHeight = dp(activity, 56)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        }
        val wrapper = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(activity, 20), dp(activity, 4), dp(activity, 20), 0)
            addView(input, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }

        val dialog = AlertDialog.Builder(activity)
            .setTitle(title)
            .setView(wrapper)
            .setPositiveButton("OK", null)
            .setNegativeButton("Cancelar", null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).textSize = 17f
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).textSize = 17f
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
        val input = EditText(activity).apply {
            this.hint = hint
            setText(initial.toString())
            textSize = 20f
            minHeight = dp(activity, 56)
            inputType = InputType.TYPE_CLASS_NUMBER
        }
        val wrapper = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(activity, 20), dp(activity, 4), dp(activity, 20), 0)
            addView(input, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }

        val dialog = AlertDialog.Builder(activity)
            .setTitle(title)
            .setView(wrapper)
            .setPositiveButton("OK", null)
            .setNegativeButton("Cancelar", null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).textSize = 17f
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).textSize = 17f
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
        val dialog = AlertDialog.Builder(activity)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton(confirmLabel) { _, _ -> onConfirm() }
            .setNegativeButton("Cancelar", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).textSize = 17f
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).textSize = 17f
        }
        return dialog
    }

    fun toast(activity: Activity, message: String) {
        Toast.makeText(activity, message, Toast.LENGTH_LONG).show()
    }

    fun dp(activity: Activity, value: Int): Int =
        (value * activity.resources.displayMetrics.density).toInt()
}
