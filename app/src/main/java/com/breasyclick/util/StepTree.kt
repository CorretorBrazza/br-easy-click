package com.breasyclick.util

import com.breasyclick.model.Action
import com.breasyclick.model.Step

/**
 * Navegação e edição de passos por **id**, inclusive dentro de regras Se/Senão.
 *
 * O modelo é uma árvore: a rotina tem passos; um passo pode ser uma regra
 * ([Action.IfElse]) com vários ramos "se" e um "senão", e cada ramo tem seus
 * próprios passos (que podem ser regras de novo).
 *
 * Editar por índice da lista renderizada quebrava a edição: a regra era
 * "recriada" no fim da rotina e passos aninhados não podiam ser vistos.
 * Aqui tudo é endereçado por um [StepPath] — a lista completa de "onde está"
 * até o passo, com o id em cada nível.
 */
object StepTree {

    /** Dono de uma lista de passos. */
    sealed class Owner {
        /** Lista principal da rotina. */
        data object Top : Owner()

        /** Ações do ramo "se" de número [branchIndex] da regra [ruleId]. */
        data class Branch(val ruleId: String, val branchIndex: Int) : Owner()

        /** Ações do "senão" da regra [ruleId]. */
        data class Else(val ruleId: String) : Owner()
    }

    /** Um nível do caminho: a lista onde o passo está, a posição e o id. */
    data class Location(
        val owner: Owner,
        val index: Int,
        val id: String
    )

    /** Caminho da raiz até um passo (o último item é o próprio passo). */
    data class Path(val locations: List<Location>) {
        init {
            require(locations.isNotEmpty()) { "Caminho vazio" }
        }

        val id: String get() = locations.last().id
        val owner: Owner get() = locations.last().owner
        val index: Int get() = locations.last().index
        val depth: Int get() = locations.size

        /** Caminho dos passos "pais" (sem o passo final). */
        val parents: List<Location> get() = locations.dropLast(1)
    }

    /** Linha pronta para a tela: ou um título de ramo, ou uma ação. */
    sealed class Row {
        data class Header(
            val label: String,
            val depth: Int,
            val ruleId: String,
            val branchIndex: Int?
        ) : Row()

        data class Action(
            val step: Step,
            val path: Path,
            val depth: Int
        ) : Row() {
            val id: String get() = step.id
        }
    }

    // ------------------------------------------------------------------ leitura

    /** Lista todos os caminhos, na ordem de execução (profundidade primeiro). */
    fun paths(steps: List<Step>): List<Path> {
        val out = ArrayList<Path>()
        collect(steps, Owner.Top, emptyList(), out)
        return out
    }

    private fun collect(
        steps: List<Step>,
        owner: Owner,
        prefix: List<Location>,
        out: MutableList<Path>
    ) {
        steps.forEachIndexed { index, step ->
            val loc = Location(owner, index, step.id)
            val path = Path(prefix + loc)
            out += path
            val rule = step.action as? Action.IfElse ?: return@forEachIndexed
            rule.branches.forEachIndexed { branchIndex, branch ->
                collect(
                    branch.steps,
                    Owner.Branch(step.id, branchIndex),
                    path.locations,
                    out
                )
            }
            collect(rule.elseSteps, Owner.Else(step.id), path.locations, out)
        }
    }

    /** Todos os passos numa lista plana (útil para validação e testes). */
    fun flattenSteps(steps: List<Step>): List<Step> {
        val out = ArrayList<Step>()
        fun walk(list: List<Step>) {
            list.forEach { step ->
                out += step
                val rule = step.action as? Action.IfElse ?: return@forEach
                rule.branches.forEach { walk(it.steps) }
                walk(rule.elseSteps)
            }
        }
        walk(steps)
        return out
    }

    /** Linhas para a tela, com títulos "Se..." e "Senão" antes dos ramos. */
    fun rows(steps: List<Step>): List<Row> {
        val out = ArrayList<Row>()
        fun walk(list: List<Step>, owner: Owner, prefix: List<Location>, depth: Int) {
            list.forEachIndexed { index, step ->
                val path = Path(prefix + Location(owner, index, step.id))
                out += Row.Action(step, path, depth)
                val rule = step.action as? Action.IfElse ?: return@forEachIndexed
                rule.branches.forEachIndexed { branchIndex, branch ->
                    val label = StepDescriber.describeCondition(branch.condition)
                        ?: "Sempre"
                    out += Row.Header(
                        label = if (rule.branches.size > 1) {
                            "$label (${branchIndex + 1}ª condição)"
                        } else {
                            label
                        },
                        depth = depth + 1,
                        ruleId = step.id,
                        branchIndex = branchIndex
                    )
                    walk(
                        branch.steps,
                        Owner.Branch(step.id, branchIndex),
                        path.locations,
                        depth + 2
                    )
                }
                if (rule.elseSteps.isNotEmpty()) {
                    out += Row.Header("Senão", depth + 1, step.id, null)
                    walk(rule.elseSteps, Owner.Else(step.id), path.locations, depth + 2)
                }
            }
        }
        walk(steps, Owner.Top, emptyList(), 0)
        return out
    }

    /** Primeiro passo com o id informado, em qualquer profundidade. */
    fun find(steps: List<Step>, id: String): Step? =
        findWithPath(steps, id)?.first

    fun findWithPath(steps: List<Step>, id: String): Pair<Step, Path>? {
        val path = paths(steps).firstOrNull { it.id == id } ?: return null
        val step = stepAt(steps, path) ?: return null
        return step to path
    }

    fun pathOf(steps: List<Step>, id: String): Path? =
        paths(steps).firstOrNull { it.id == id }

    /**
     * Passo no fim do caminho, ou null quando a árvore mudou e o caminho
     * aponta para outro lugar (o id de cada nível é conferido).
     *
     * Cada nível manda olhar na lista indicada pelo nível **seguinte**: era
     * esse detalhe que fazia "encontrar um passo dentro da regra" falhar.
     */
    fun stepAt(steps: List<Step>, path: Path): Step? {
        var list: List<Step> = steps
        var current: Step? = null
        path.locations.forEachIndexed { level, loc ->
            val found = list.getOrNull(loc.index) ?: return null
            if (found.id != loc.id) return null
            current = found
            val next = path.locations.getOrNull(level + 1) ?: return@forEachIndexed
            val rule = found.action as? Action.IfElse ?: return null
            list = when (val owner = next.owner) {
                is Owner.Branch -> rule.branches.getOrNull(owner.branchIndex)?.steps.orEmpty()
                is Owner.Else -> rule.elseSteps
                Owner.Top -> return null
            }
        }
        return current
    }

    // ------------------------------------------------------------------ escrita

    /** Substitui o passo endereçado pelo resultado de [transform]. */
    fun update(
        steps: List<Step>,
        path: Path,
        transform: (Step) -> Step
    ): List<Step> = mapAt(steps, path.locations, transform)

    /** Troca o passo inteiro, preservando via de regra o id. */
    fun replace(steps: List<Step>, path: Path, step: Step): List<Step> =
        update(steps, path) { current ->
            step.copy(id = current.id)
        }

    /** Remove o passo (e, se for uma regra, tudo que está dentro dela). */
    fun remove(steps: List<Step>, path: Path): List<Step> =
        mutateList(steps, path) { list ->
            list.filterIndexed { index, _ -> index != path.index }
        }

    /** Insere [step] logo depois do passo endereçado, na mesma lista. */
    fun insertAfter(steps: List<Step>, path: Path, step: Step): List<Step> =
        mutateList(steps, path) { list ->
            val at = (path.index + 1).coerceIn(0, list.size)
            list.toMutableList().apply { add(at, step) }
        }

    /** Insere [step] antes do passo endereçado, na mesma lista. */
    fun insertBefore(steps: List<Step>, path: Path, step: Step): List<Step> =
        mutateList(steps, path) { list ->
            val at = path.index.coerceIn(0, list.size)
            list.toMutableList().apply { add(at, step) }
        }

    /** Move o passo uma posição para cima ou para baixo dentro da sua lista. */
    fun move(steps: List<Step>, path: Path, delta: Int): List<Step> = mutateList(steps, path) { list ->
        val from = path.index
        val to = from + delta
        if (from !in list.indices || to !in list.indices) {
            list
        } else {
            list.toMutableList().apply {
                val item = removeAt(from)
                add(to, item)
            }
        }
    }

    fun append(steps: List<Step>, step: Step): List<Step> = steps + step

    /**
     * Garante que cada passo tem id único na árvore. Ids repetidos faziam
     * editar um passo alterar (ou apagar) outro — resquício da migração antiga.
     * A primeira ocorrência de cada id é preservada; as seguintes ganham id novo.
     */
    fun ensureUniqueIds(steps: List<Step>): List<Step> {
        val seen = HashSet<String>()
        fun fix(list: List<Step>): List<Step> = list.map { step ->
            var id = step.id
            if (id.isBlank() || !seen.add(id)) {
                id = newId(seen)
                seen.add(id)
            }
            val rule = step.action as? Action.IfElse
            if (rule == null) {
                step.copy(id = id)
            } else {
                step.copy(
                    id = id,
                    action = rule.copy(
                        branches = rule.branches.map { b -> b.copy(steps = fix(b.steps)) },
                        elseSteps = fix(rule.elseSteps)
                    )
                )
            }
        }
        return fix(steps)
    }

    fun duplicateIds(steps: List<Step>): List<String> {
        val seen = HashSet<String>()
        val dup = LinkedHashSet<String>()
        flattenSteps(steps).forEach { if (!seen.add(it.id)) dup += it.id }
        return dup.toList()
    }

    private fun newId(seen: Set<String>): String {
        var candidate: String
        do {
            candidate = java.util.UUID.randomUUID().toString()
        } while (candidate in seen)
        return candidate
    }

    // ------------------------------------------------------------- reconstrução

    private fun mapAt(
        steps: List<Step>,
        locations: List<Location>,
        transform: (Step) -> Step
    ): List<Step> {
        if (locations.isEmpty()) return steps
        val head = locations.first()
        if (locations.size == 1) {
            return steps.mapIndexed { index, step ->
                // Confere o id: se a lista mudou desde que o caminho foi criado
                // (desfazer, exclusão em outro lugar), nada é alterado por engano.
                if (index == head.index && step.id == head.id) transform(step) else step
            }
        }
        val rest = locations.drop(1)
        return steps.mapIndexed { index, step ->
            if (index == head.index && step.id == head.id) {
                mapInto(step, rest, transform)
            } else {
                step
            }
        }
    }

    private fun mapInto(
        step: Step,
        rest: List<Location>,
        transform: (Step) -> Step
    ): Step {
        val rule = step.action as? Action.IfElse ?: return step
        return when (val owner = rest.first().owner) {
            is Owner.Branch -> {
                if (owner.ruleId != step.id) return step
                step.copy(
                    action = rule.copy(
                        branches = rule.branches.mapIndexed { index, branch ->
                            if (index == owner.branchIndex) {
                                branch.copy(steps = mapAt(branch.steps, rest, transform))
                            } else {
                                branch
                            }
                        }
                    )
                )
            }
            is Owner.Else -> {
                if (owner.ruleId != step.id) return step
                step.copy(
                    action = rule.copy(elseSteps = mapAt(rule.elseSteps, rest, transform))
                )
            }
            Owner.Top -> step
        }
    }

    /** Aplica [transform] na lista que contém o passo endereçado. */
    private fun mutateList(
        steps: List<Step>,
        path: Path,
        transform: (List<Step>) -> List<Step>
    ): List<Step> {
        val owner = path.owner
        if (owner is Owner.Top) {
            // Mesma proteção do mapAt: só mexe se o passo ainda é o do caminho.
            if (steps.getOrNull(path.index)?.id != path.id) return steps
            return transform(steps)
        }
        val target = stepAt(steps, path) ?: return steps
        if (target.id != path.id) return steps
        return mapAt(steps, path.parents) { parent ->
            applyToNested(parent, owner, transform)
        }
    }

    private fun applyToNested(
        step: Step,
        owner: Owner,
        transform: (List<Step>) -> List<Step>
    ): Step {
        val rule = step.action as? Action.IfElse ?: return step
        return when (owner) {
            is Owner.Branch -> {
                if (owner.ruleId != step.id) return step
                step.copy(
                    action = rule.copy(
                        branches = rule.branches.mapIndexed { index, branch ->
                            if (index == owner.branchIndex) {
                                branch.copy(steps = transform(branch.steps))
                            } else {
                                branch
                            }
                        }
                    )
                )
            }
            is Owner.Else -> {
                if (owner.ruleId != step.id) return step
                step.copy(action = rule.copy(elseSteps = transform(rule.elseSteps)))
            }
            Owner.Top -> step
        }
    }
}
