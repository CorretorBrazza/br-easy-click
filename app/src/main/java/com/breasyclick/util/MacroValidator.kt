package com.breasyclick.util

import com.breasyclick.model.Action
import com.breasyclick.model.Branch
import com.breasyclick.model.Condition
import com.breasyclick.model.LoopMode
import com.breasyclick.model.Macro
import com.breasyclick.model.RepeatPolicy
import com.breasyclick.model.Step
import com.breasyclick.model.TextQuery
import com.breasyclick.model.Trigger

object MacroValidator {

    private const val MAX_WAIT_MS = 10 * 60 * 1000L
    private const val MAX_LOOP_TIMEOUT_MS = 24 * 60 * 60 * 1000L
    private const val MAX_LOOP_ITERATIONS = 10_000

    /** Tempo total de uma rotina "por X tempo": de 1 segundo a 24 horas. */
    const val MIN_DURATION_MS = 1_000L
    const val MAX_DURATION_MS = 24 * 60 * 60 * 1000L

    sealed class Result {
        data object Ok : Result()
        data class Warn(val reason: String) : Result()
        data class Error(val reason: String) : Result()
    }

    fun validate(macro: Macro, pm: android.content.pm.PackageManager): Result {
        if (macro.name.isBlank()) return Result.Error("Dê um nome para a rotina")
        if (macro.targetPackage.isBlank()) return Result.Error("Escolha o aplicativo da rotina")
        if (macro.targetPackage == "com.breasyclick") {
            return Result.Error("Não é permitido usar o próprio BR Easy Click como alvo")
        }

        val pkgInfo = try {
            @Suppress("DEPRECATION")
            pm.getApplicationInfo(macro.targetPackage, 0)
        } catch (_: android.content.pm.PackageManager.NameNotFoundException) {
            return Result.Error("O aplicativo escolhido não está instalado")
        }
        var warning: String? = null
        when (pkgInfo.category) {
            android.content.pm.ApplicationInfo.CATEGORY_GAME ->
                return Result.Error("O BR Easy Click não é destinado a jogos")
            android.content.pm.ApplicationInfo.CATEGORY_UNDEFINED ->
                warning = "Não foi possível confirmar que este app não é um jogo"
            else -> Unit
        }

        if (macro.steps.isEmpty()) return Result.Error("Adicione pelo menos uma ação na rotina")

        (macro.startTrigger as? Trigger.OnTextAppear)?.let {
            if (it.query.value.isBlank()) return Result.Error("O texto do gatilho está vazio")
        }
        (macro.repeat as? RepeatPolicy.N)?.let {
            if (it.count <= 0) return Result.Error("A repetição deve ser maior que zero")
        }
        (macro.repeat as? RepeatPolicy.ForDuration)?.let {
            if (it.ms < MIN_DURATION_MS || it.ms > MAX_DURATION_MS) {
                return Result.Error("O tempo da repetição deve ficar entre 1 segundo e 24 horas")
            }
        }
        if (macro.intervalMs < Macro.MIN_INTERVAL_MS || macro.intervalMs > Macro.MAX_INTERVAL_MS) {
            return Result.Error(
                "O intervalo entre toques deve ficar entre ${Macro.MIN_INTERVAL_MS} e " +
                    "${Macro.MAX_INTERVAL_MS} ms"
            )
        }

        macro.steps.forEachIndexed { index, step ->
            validateStep(step, "Ação ${index + 1}", inLoop = false, totalTopSteps = macro.steps.size)?.let { return it }
        }
        return if (warning != null) Result.Warn(warning) else Result.Ok
    }

    private fun validateStep(step: Step, label: String, inLoop: Boolean, totalTopSteps: Int): Result? {
        validateCondition(step.condition, label)?.let { return it }

        when (val action = step.action) {
            is Action.TapPoint -> if (action.xPct !in 0f..1f || action.yPct !in 0f..1f) {
                return Result.Error("$label: a posição do toque está fora da tela")
            }

            is Action.TapNode -> validateQuery(action.query, label)?.let { return it }

            is Action.Swipe -> if (listOf(action.x1Pct, action.y1Pct, action.x2Pct, action.y2Pct)
                    .any { it !in 0f..1f }
            ) {
                return Result.Error("$label: o deslize está fora da tela")
            }

            is Action.Global -> Unit

            is Action.Wait -> if (action.ms < 0 || action.ms > MAX_WAIT_MS) {
                return Result.Error("$label: tempo de espera inválido")
            }

            is Action.WaitText -> {
                validateQuery(action.query, label)?.let { return it }
                if (action.timeoutMs <= 0 || action.timeoutMs > MAX_WAIT_MS) {
                    return Result.Error("$label: tempo máximo de espera inválido")
                }
            }

            is Action.IfElse -> {
                if (action.branches.isEmpty() && action.elseSteps.isEmpty()) {
                    return Result.Error("$label: regra condicional vazia")
                }
                if (action.waitMs < 0 || action.waitMs > MAX_WAIT_MS) {
                    return Result.Error("$label: tempo de espera da condição inválido")
                }
                action.branches.forEachIndexed { branchIndex, branch ->
                    validateBranch(branch, "$label, regra ${branchIndex + 1}", inLoop, totalTopSteps)?.let { return it }
                }
                action.elseSteps.forEachIndexed { elseIndex, elseStep ->
                    validateStep(elseStep, "$label, senão ${elseIndex + 1}", inLoop, totalTopSteps)?.let { return it }
                }
            }

            is Action.Loop -> {
                if (action.body.isEmpty()) return Result.Error("$label: o loop não tem ações dentro")
                if (action.mode == LoopMode.UNTIL || action.mode == LoopMode.WHILE) {
                    validateCondition(action.condition, "$label, condição do loop")?.let { return it }
                    if (action.condition == Condition.None) {
                        return Result.Error("$label: defina a condição do loop")
                    }
                }
                if (action.mode == LoopMode.DURATION && action.timeoutMs <= 0) {
                    return Result.Error("$label: informe a duração do loop")
                }
                if (action.mode == LoopMode.TIMES && action.times <= 0) {
                    return Result.Error("$label: a quantidade de repetições deve ser maior que zero")
                }
                if (action.timeoutMs < 0 || action.timeoutMs > MAX_LOOP_TIMEOUT_MS) {
                    return Result.Error("$label: tempo limite do loop inválido")
                }
                if (action.maxIterations < 0 || action.maxIterations > MAX_LOOP_ITERATIONS) {
                    return Result.Error("$label: limite de tentativas inválido")
                }
                action.body.forEachIndexed { bodyIndex, bodyStep ->
                    validateStep(bodyStep, "$label, dentro do loop ${bodyIndex + 1}", true, totalTopSteps)?.let { return it }
                }
            }

            Action.BreakLoop -> if (!inLoop) return Result.Error("$label: \"Sair do loop\" só funciona dentro de um loop")
            Action.ContinueLoop -> if (!inLoop) return Result.Error("$label: \"Próxima tentativa\" só funciona dentro de um loop")

            is Action.GetText -> {
                if (action.query.value.isBlank() && action.regex.isNullOrBlank()) {
                    return Result.Error("$label: informe o texto ou regex para leitura")
                }
                if (action.saveTo.isEmpty() && action.saveRawTo.isNullOrBlank()) {
                    return Result.Error("$label: escolha ao menos uma variável para salvar")
                }
            }

            is Action.SetVariable -> {
                if (action.name.isBlank()) return Result.Error("$label: nome da variável vazio")
            }

            is Action.LaunchApp -> {
                if (action.packageName.isBlank()) return Result.Error("$label: pacote do app vazio")
            }

            is Action.HttpRequest -> {
                if (action.url.isBlank()) return Result.Error("$label: URL vazia")
                val m = action.method.uppercase()
                if (m !in listOf("GET", "POST", "PUT", "PATCH", "DELETE")) {
                    return Result.Error("$label: método HTTP inválido")
                }
            }

            is Action.Notify -> {
                if (action.title.isBlank()) return Result.Error("$label: título da notificação vazio")
            }

            is Action.StartRoutine -> {
                if (action.macroId.isBlank()) return Result.Error("$label: rotina alvo não informada")
            }

            Action.Stop, Action.GoToStart -> Unit
            is Action.GoToStep -> if (action.stepIndex !in 0 until totalTopSteps) {
                return Result.Error("$label: passo de destino inexistente")
            }
        }

        val timeout = step.timeoutMs
        if (timeout != null && timeout <= 0) {
            return Result.Error("$label: o tempo limite deve ser maior que zero")
        }
        return null
    }

    private fun validateBranch(branch: Branch, label: String, inLoop: Boolean, totalTopSteps: Int): Result? {
        validateCondition(branch.condition, label)?.let { return it }
        branch.steps.forEachIndexed { index, step ->
            validateStep(step, "$label, ação ${index + 1}", inLoop, totalTopSteps)?.let { return it }
        }
        return null
    }

    private fun validateCondition(condition: Condition, label: String): Result? = when (condition) {
        Condition.None -> null
        is Condition.Delay -> if (condition.ms < 0) {
            Result.Error("$label: o tempo de espera não pode ser negativo")
        } else null
        is Condition.TextAppear -> validateQuery(condition.query, label)
        is Condition.TextDisappear -> validateQuery(condition.query, label)
        is Condition.Compare -> {
            if (condition.left.isBlank()) Result.Error("$label: variável/valor da comparação vazio")
            else null
        }
    }

    private fun validateQuery(query: TextQuery, label: String): Result? =
        if (query.value.isBlank()) Result.Error("$label: o texto está vazio") else null
}
