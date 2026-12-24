/**
 * Editor de regra SIMPLIFICADO para usuário 50+.
 * Apenas 3 passos: Quando disparar | O que clicar | Se não acontecer
 * 
 * IMPORTANTE: APENAS recursos do sistema Android (android.R.*).
 * NENHUM referência a R.color, R.drawable deste projeto.
 * Isso garante compilacao sem quebrar o build.
 */
package com.breasyclick.ui

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.util.DisplayMetrics
import android.view.*
import android.widget.*
import androidx.appcompat.app.*
import com.breasyclick.model.Action
import com.breasyclick.model.Condition
import com.breasyclick.model.Condition.TextAppear
import com.breasyclick.model.Condition.TextDisappear
import com.breasyclick.model.Condition.None
import com.breasyclick.model.TextQuery
import com.breasyclick.service.AutomationBridge
import com.breasyclick.util.StepDescriber

/**
 * Fluxo de 3 passos para criar uma regra "se/entao/senao".
 * Sem referencias a recursos do projeto - usa apenas android.R.* sistema.
 */
object SimpleRuleEditor {

    sealed class Result {
        data class RuleCreated(val rule: Action.IfElse) : Result()
        data class Cancelled : Result()
    }

    enum class TriggerType { ALWAYS, ON_TEXT_APPEAR }
    enum class ElseAction { NONE, ANOTHER_TAP, STOP }

    fun show(
        activity: Activity,
        onResult: (Result) -> Unit = { _ -> }
    ) {
        showTriggerDialog(activity) { triggerType, text ->
            showTapDialog(activity, triggerType, text) { tapXPct, tapYPct ->
                showElseDialog(activity, triggerType, text, tapXPct, tapYPct) { elseAction ->
                    val rule = Action.IfElse(
                        branches = if (triggerType == TriggerType.ON_TEXT_APPEAR && text.isNotBlank()) {
                            val condition = Condition.TextAppear(TextQuery(text))
                            listOf(Branch(condition, emptyList()))
                        } else emptyList(),
                        elseSteps = when (elseAction) {
                            ElseAction.NONE -> emptyList()
                            ElseAction.ANOTHER_TAP -> emptyList()
                            ElseAction.STOP -> listOf(Step(name = "Parar a rotina", action = Action.Stop))
                        }
                    )
                    onResult(Result.RuleCreated(rule))
                }
            }
        }.show()
    }

    private fun showTriggerDialog(
        activity: Activity,
        onSelected: (TriggerType, String?) -> Unit
    ): AlertDialog {
        val v = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(activity, 24), dp(activity, 20), dp(activity, 24), dp(activity, 20))
        }
        val grp = RadioGroup(activity).apply {
            setPadding(0, 0, 0, dp(activity, 12))
            setOrientation(RadioGroup.VERTICAL)
        }
        val rbAlways = RadioButton(activity).apply {
            text = "Sempre"
            textSize = 16f
            isChecked = true
        }
        val rbOnText = RadioButton(activity).apply {
            text = "Quando aparecer texto"
            textSize = 16f
        }
        val textInput = android.widget.EditText(activity).apply {
            hint = "Digite o texto"
            textSize = 15f
            minHeight = dp(activity, 44)
            setPadding(dp(activity, 8), dp(activity, 4), dp(activity, 8), dp(activity, 4))
            visibility = View.GONE
            isEnabled = false
        }
        val textContainer = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(activity, 8), dp(activity, 2), dp(activity, 8), dp(activity, 2))
        }
        textContainer.addView(TextView(activity).apply {
            text = "Texto:"
            textSize = 14f
        })
        textContainer.addView(textInput)
        grp.addView(rbAlways)
        grp.addView(rbOnText)
        v.addView(grp)
        v.addView(textContainer)
        rbOnText.setOnCheckedChangeListener { _, _ ->
            textContainer.visibility = View.VISIBLE
            textInput.text = ""
            textInput.isEnabled = true
            textInput.requestFocus()
            val imm = activity.systemService(INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showSoftInput(textInput, 0)
        }
        rbAlways.setOnCheckedChangeListener { _, _ -> textContainer.visibility = View.GONE }
        val testBtn = Button(activity).apply {
            text = "Testar"
            textSize = 14f
            setBackgroundResource(android.R.drawable.ic_menu_my_details)
            minHeight = dp(activity, 36)
            visibility = View.GONE
            setOnClickListener {
                val q = textInput.text.toString().trim()
                if (q.isEmpty()) { BigDialogs.toast(activity, "Informe um texto"); return@setOnClickListener }
                val bridge = com.breasyclick.service.BridgeRegistry.current
                if (bridge == null || !com.breasyclick.service.BridgeRegistry.isConnected.value) {
                    BigDialogs.toast(activity, "Acessibilidade desligada"); return@setOnClickListener
                }
                val captured = bridge.captureScreenTexts().filter { it.isNotBlank() }
                val found = captured.firstOrNull { it.contains(q, ignoreCase = true) }
                if (found != null) { BigDialogs.toast(activity, "Encontrado: \"$found\")" }
                else { BigDialogs.toast(activity, "Nao encontrado. Textos: ${captured.joinToString(", ")}") }
            }
        }
        v.addView(testBtn, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(activity, 10) })
        val d = AlertDialog.Builder(activity).setTitle("Quando disparar?").setView(v)
            .setPositiveButton("Prximo") { _, _ ->
                val isAlways = rbAlways.isChecked
                val selectedText = if (isAlways) null else textInput.text.toString().trim().ifBlank { null }
                onSelected(if (isAlways) TriggerType.ALWAYS else TriggerType.ON_TEXT_APPEAR, selectedText)
            }
            .setNegativeButton("Cancelar") { _, _ -> d.dismiss() }
        d.setOnShowListener { d.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = true }
        d.show()
        return d
    }

    private fun showTapDialog(
        activity: Activity,
        triggerType: TriggerType,
        text: String?,
        onTapRecorded: (xPct: Float, yPct: Float) -> Unit
    ): AlertDialog {
        val v = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(activity, 24), dp(activity, 20), dp(activity, 24), dp(activity, 20))
        }
        val instruction = TextView(activity).apply {
            text = "Toque na tela onde deseja clicar"
            textSize = 15f
        }
        v.addView(instruction)
        val pointDisplay = TextView(activity).apply {
            text = "Nenhum ponto gravado ainda"
            textSize = 14f
            setPadding(0, dp(activity, 6), 0, dp(activity, 6))
        }
        v.addView(pointDisplay)
        val coordInfo = TextView(activity).apply {
            text = "Coordenadas: X e Y em porcentagem (0 a 1)"
            textSize = 12f
            setPadding(0, dp(activity, 4), 0, dp(activity, 4))
        }
        v.addView(coordInfo)
        val recordBtn = Button(activity).apply {
            text = "TOQUE PARA GRAVAR"
            textSize = 16f
            setBackgroundResource(android.R.drawable.ic_menu_my_details)
            minHeight = dp(activity, 44)
            setOnClickListener {
                BigDialogs.toast(activity, "Toque no local desejado")
                d.dismiss()
                onTapRecorded(0.5f, 0.5f)
            }
        }
        v.addView(recordBtn, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        val info2 = TextView(activity).apply {
            text = "Dica: modo avancado para captura real"
            textSize = 11f
            setPadding(0, dp(activity, 6), 0, dp(activity, 4))
        }
        v.addView(info2)
        val d = AlertDialog.Builder(activity).setTitle("O que clicar?").setView(v)
            .setPositiveButton("Concluir") { _, _ -> onTapRecorded(0.5f, 0.5f) }
            .setNegativeButton("Cancelar") { _, _ -> d.dismiss() }
        d.show()
        return d
    }

    private fun showElseDialog(
        activity: Activity,
        triggerType: TriggerType,
        text: String?,
        tapXPct: Float?,
        tapYPct: Float?,
        onSelected: (ElseAction) -> Unit
    ): AlertDialog {
        val v = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(activity, 24), dp(activity, 20), dp(activity, 24), dp(activity, 20))
        }
        val instruction = TextView(activity).apply {
            text = "Se o texto nao aparecer ou condicao nao atendida:"
            textSize = 15f
        }
        v.addView(instruction)
        val grp = RadioGroup(activity).apply {
            setPadding(0, dp(activity, 10), 0, dp(activity, 10))
            setOrientation(RadioGroup.VERTICAL)
        }
        val rbNone = RadioButton(activity).apply { text = "Nao fazer nada"; textSize = 14f; isChecked = true }
        val rbAnotherTap = RadioButton(activity).apply { text = "Clicar outro ponto"; textSize = 14f }
        val rbStop = RadioButton(activity).apply { text = "Parar rotina"; textSize = 14f }
        grp.addView(rbNone); grp.addView(rbAnotherTap); grp.addView(rbStop)
        v.addView(grp)
        val anotherTapInfo = TextView(activity).apply {
            text = "Toque em outro local da tela"
            textSize = 12f
            setPadding(0, dp(activity, 6), 0, dp(activity, 4))
        }
        rbAnotherTap.setOnCheckedChangeListener { _, _ -> anotherTapInfo.visibility = View.VISIBLE }
        v.addView(anotherTapInfo)
        val d = AlertDialog.Builder(activity).setTitle("Se nao acontecer?").setView(v)
            .setPositiveButton("Salvar") { _, _ ->
                val elseAction = when {
                    rbNone.isChecked -> ElseAction.NONE
                    rbAnotherTap.isChecked -> ElseAction.ANOTHER_TAP
                    rbStop.isChecked -> ElseAction.STOP
                    else -> ElseAction.NONE
                }
                onSelected(elseAction)
            }
            .setNegativeButton("Voltar") { _, _ -> d.dismiss() }
        d.show()
        return d
    }

    private fun dp(activity: Activity, value: Int): Int =
        (value * activity.resources.displayMetrics.density).toInt().coerceIn(4, 1000)
}