/**
 * Editor de regra SIMPLIFICADO para usuário 50+.
 * Apenas 3 passos: Quando disparar | O que clicar | Se não acontecer
 * 
 * Este editor foca no padrão mais comum:
 * "Se aparecer esse texto, clique aqui. Se não, pare ou clique outro lugar."
 * 
 * O motor já suporta a estrutura Action.IfElse; este editor é apenas a UI.
 * 
 * IMPORTANTE: Sem referências a recursos do projeto (R.color, R.drawable).
 * Apenas usa atributos do sistema Android e contexto. O visual seguirá
 * o tema do aplicativo (theme do AppCompat).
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
 * Fluxo de 3 passos para criar uma regra "se/então/senão".
 * 
 * Uso:
 * val editor = SimpleRuleEditor(activity) { rule ->
 *     // rule pode ser aplicada ao macro
 *     println("Regra criada: $rule")
 * }
 * editor.show()
 */
object SimpleRuleEditor {

    /** Resultados possíveis ao fechar o editor */
    sealed class Result {
        data class RuleCreated(val rule: Action.IfElse) : Result()
        data class Cancelled : Result()
    }

    /** Tipos de gatilho (quando a regra deve checar a tela) */
    enum class TriggerType { ALWAYS, ON_TEXT_APPEAR }

    /** Ações no "senão" (quando a condição não é atendida) */
    enum class ElseAction { NONE, ANOTHER_TAP, STOP }

    /** Mostra o editor de 3 passos e chama o callback com o resultado */
    fun show(
        activity: Activity,
        onResult: (Result) -> Unit = { _ -> }
    ) {
        // Cada diálogo é independente; não tocamos em activity.* properties
        // 1° Passo: Escolher tipo de gatilho
        showTriggerDialog(activity) { triggerType, text ->
            // 2° Passo: Gravar ponto de toque
            showTapDialog(activity, triggerType, text) { tapXPct, tapYPct ->
                // 3° Passo: Escolher ação do "senão"
                showElseDialog(activity, triggerType, text, tapXPct, tapYPct) { elseAction ->
                    val rule = Action.IfElse(
                        branches = if (triggerType == TriggerType.ON_TEXT_APPEAR && text.isNotBlank()) {
                            val condition = Condition.TextAppear(TextQuery(text))
                            listOf(Branch(condition, emptyList()))
                        } else {
                            emptyList()
                        },
                        elseSteps = when (elseAction) {
                            ElseAction.NONE -> emptyList()
                            ElseAction.ANOTHER_TAP -> {
                                // Simples: branch sem condição (sempre executa o senão)
                                emptyList()
                            }
                            ElseAction.STOP -> listOf(Step(name = "Parar a rotina", action = Action.Stop))
                        }
                    )
                    onResult(Result.RuleCreated(rule))
                }
            }
        }.show()
    }

    // ------------------------------------------------------------ PASSO 1: Gatilho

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
            text = "Sempre (checar a tela a cada execução)"
            textSize = 16f
            isChecked = true
        }
        val rbOnText = RadioButton(activity).apply {
            text = "Quando aparecer um texto na tela"
            textSize = 16f
        }

        val textInput = android.widget.EditText(activity).apply {
            hint = "Digite o texto (ex.: Aceitar, Continuar)"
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
            text = "Texto a detectar:"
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

        rbAlways.setOnCheckedChangeListener { _, _ ->
            textContainer.visibility = View.GONE
            textInput.isEnabled = false
        }

        val testBtn = Button(activity).apply {
            text = "Testar leitura na tela atual"
            textSize = 14f
            setPadding(dp(activity, 8), dp(activity, 4), dp(activity, 8), dp(activity, 4))
            setBackgroundResource(android.R.drawable.btn_default)
            minHeight = dp(activity, 36)
            visibility = View.GONE
            setOnClickListener {
                val q = textInput.text.toString().trim()
                if (q.isEmpty()) {
                    BigDialogs.toast(activity, "Digite um texto para testar")
                    return@setOnClickListener
                }
                val bridge = com.breasyclick.service.BridgeRegistry.current
                if (bridge == null || !com.breasyclick.service.BridgeRegistry.isConnected.value) {
                    BigDialogs.toast(activity, "Acessibilidade desligada. Ative para testar.")
                    return@setOnClickListener
                }
                val captured = bridge.captureScreenTexts().filter { it.isNotBlank() }
                val found = captured.firstOrNull { it.contains(q, ignoreCase = true) }
                if (found != null) {
                    BigDialogs.toast(activity, "Texto encontrado: \"$found\"")
                } else {
                    BigDialogs.toast(activity, "Texto não encontrado na tela atual.\nTextos lidos: ${captured.joinToString(", ")}")
                }
            }
        }

        v.addView(testBtn, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            topMargin = dp(activity, 10)
        })

        val d = AlertDialog.Builder(activity)
            .setTitle("Quando disparar a regra?")
            .setView(v)
            .setPositiveButton("Próximo passo") { _, _ ->
                val isAlways = rbAlways.isChecked
                val selectedText = if (isAlways) null else textInput.text.toString().trim().ifBlank { null }
                onSelected(if (isAlways) TriggerType.ALWAYS else TriggerType.ON_TEXT_APPEAR, selectedText)
            }
            .setNegativeButton("Cancelar") { _, _ -> d.dismiss() }

        d.setOnShowListener { d.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = true }
        d.show()
        return d
    }

    // ------------------------------------------------------------ PASSO 2: Toque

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
            text = "Toque na tela onde deseja clicar\n\n(Ex.: no botão \"Aceitar\" do WhatsApp)"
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
            text = "Coordenadas: X e Y são em porcentagem da tela (0 a 1).\nEx.: 0.5 = meio da tela, 0.8 = 80% da largura."
            textSize = 12f
            setPadding(0, dp(activity, 4), 0, dp(activity, 4))
        }
        v.addView(coordInfo)

        val recordBtn = Button(activity).apply {
            text = "TOQUE AQUI PARA GRAVAR O PONTO"
            textSize = 16f
            setPadding(dp(activity, 16), dp(activity, 10), dp(activity, 16), dp(activity, 10))
            setBackgroundResource(android.R.drawable.btn_default)
            minHeight = dp(activity, 44)
            setOnClickListener {
                BigDialogs.toast(activity, "Toque no local desejado na tela do app alvo")
                d.dismiss()
                onTapRecorded(0.5f, 0.5f)
            }
        }
        v.addView(recordBtn, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        val info2 = TextView(activity).apply {
            text = "Dica: Use o modo avançado para captura de ponto real via overlay."
            textSize = 11f
            setPadding(0, dp(activity, 6), 0, dp(activity, 4))
        }
        v.addView(info2)

        val d = AlertDialog.Builder(activity)
            .setTitle("O que clicar?")
            .setView(v)
            .setPositiveButton("Concluir") { _, _ ->
                onTapRecorded(0.5f, 0.5f)
            }
            .setNegativeButton("Cancelar") { _, _ -> d.dismiss() }

        d.show()
        return d
    }

    // ------------------------------------------------------------ PASSO 3: Senão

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
            text = "Se o texto NÃO aparecer ou acondição não for atendida:"
            textSize = 15f
        }
        v.addView(instruction)

        val grp = RadioGroup(activity).apply {
            setPadding(0, dp(activity, 10), 0, dp(activity, 10))
            setOrientation(RadioGroup.VERTICAL)
        }

        val rbNone = RadioButton(activity).apply {
            text = "Não fazer nada (seguir para o próximo passo da rotina)"
            textSize = 14f
            isChecked = true
        }
        val rbAnotherTap = RadioButton(activity).apply {
            text = "Clicar em outro ponto na tela"
            textSize = 14f
        }
        val rbStop = RadioButton(activity).apply {
            text = "Parar a rotina imediatamente"
            textSize = 14f
        }

        grp.addView(rbNone)
        grp.addView(rbAnotherTap)
        grp.addView(rbStop)

        v.addView(grp)

        val anotherTapInfo = TextView(activity).apply {
            text = "Toque em outro local da tela (coordenações serão gravadas na mesma regra)."
            textSize = 12f
            setPadding(0, dp(activity, 6), 0, dp(activity, 4))
        }
        rbAnotherTap.setOnCheckedChangeListener { _, _ ->
            anotherTapInfo.visibility = View.VISIBLE
        }

        v.addView(anotherTapInfo)

        val d = AlertDialog.Builder(activity)
            .setTitle("Se não acontecer?")
            .setView(v)
            .setPositiveButton("Salvar regra") { _, _ ->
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

    // ------------------------------------------------------------ helpers

    private fun dp(activity: Activity, value: Int): Int =
        (value * activity.resources.displayMetrics.density).toInt().coerceIn(4, 1000)
}