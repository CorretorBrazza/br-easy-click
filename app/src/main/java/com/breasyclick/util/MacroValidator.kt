package com.breasyclick.util

import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import com.breasyclick.model.Action
import com.breasyclick.model.Condition
import com.breasyclick.model.Macro
import com.breasyclick.model.RepeatPolicy
import com.breasyclick.model.Trigger

object MacroValidator {

    sealed class Result {
        data object Ok : Result()
        data class Warn(val reason: String) : Result()
        data class Error(val reason: String) : Result()
    }

    fun validate(macro: Macro, pm: PackageManager): Result {
        if (macro.name.isBlank()) return Result.Error("Nome da macro é obrigatório")
        if (macro.targetPackage.isBlank()) return Result.Error("Selecione o aplicativo alvo")
        if (macro.targetPackage == "com.breasyclick") {
            return Result.Error("Não é permitido apontar para o próprio BR Easy Click")
        }

        val pkgInfo = try {
            @Suppress("DEPRECATION")
            pm.getApplicationInfo(macro.targetPackage, 0)
        } catch (_: PackageManager.NameNotFoundException) {
            return Result.Error("Aplicativo alvo não instalado")
        }
        when (pkgInfo.category) {
            ApplicationInfo.CATEGORY_GAME ->
                return Result.Error("BR Easy Click não é destinado a jogos")
            ApplicationInfo.CATEGORY_UNDEFINED ->
                return Result.Warn("Não foi possível confirmar que este app não é um jogo")
            else -> Unit
        }

        if (macro.steps.isEmpty()) return Result.Error("A macro precisa de pelo menos um passo")

        (macro.startTrigger as? Trigger.OnTextAppear)?.let {
            if (it.query.value.isBlank()) return Result.Error("Gatilho de texto vazio")
        }
        (macro.repeat as? RepeatPolicy.N)?.let {
            if (it.count <= 0) return Result.Error("Repetição deve ser maior que zero")
        }

        macro.steps.forEachIndexed { i, step ->
            when (val c = step.condition) {
                is Condition.Delay -> if (c.ms < 0) return Result.Error("Passo ${i + 1}: delay negativo")
                is Condition.TextAppear -> if (c.query.value.isBlank()) {
                    return Result.Error("Passo ${i + 1}: texto da condição vazio")
                }
                is Condition.TextDisappear -> if (c.query.value.isBlank()) {
                    return Result.Error("Passo ${i + 1}: texto da condição vazio")
                }
                Condition.None -> Unit
            }
            when (val a = step.action) {
                is Action.TapPoint -> if (a.xPct !in 0f..1f || a.yPct !in 0f..1f) {
                    return Result.Error("Passo ${i + 1}: coordenada fora da tela")
                }
                is Action.TapNode -> if (a.query.value.isBlank()) {
                    return Result.Error("Passo ${i + 1}: consulta de texto vazia")
                }
                is Action.Swipe -> if (listOf(a.x1Pct, a.y1Pct, a.x2Pct, a.y2Pct).any { it !in 0f..1f }) {
                    return Result.Error("Passo ${i + 1}: swipe fora da tela")
                }
                is Action.Global -> Unit
                is Action.IfElse -> if (a.branches.isEmpty() && a.elseSteps.isEmpty()) {
                    return Result.Error("Passo ${i + 1}: bloco If/Else vazio")
                }
            }
            val timeout = step.timeoutMs
            if (timeout != null && timeout <= 0) {
                return Result.Error("Passo ${i + 1}: timeout deve ser maior que zero")
            }
        }
        return Result.Ok
    }
}
