package com.breasyclick.util

import com.breasyclick.model.Action
import com.breasyclick.model.Step

/** Navegação por caminho (id) em árvore de passos (IfElse / Loop). */
object StepTree {

    sealed class Owner {
        data object Top : Owner()
        data class Branch(val ruleId: String, val branchIndex: Int) : Owner()
        data class Else(val ruleId: String) : Owner()
        data class LoopBody(val loopId: String) : Owner()
    }

    data class Location(val owner: Owner, val index: Int, val id: String)
    data class Path(val locations: List<Location>) {
        init { require(locations.isNotEmpty()) }
        val owner: Owner get() = last.owner
        val index: Int get() = last.index
        val id: String get() = last.id
        val depth: Int get() = locations.size
        val last: Location get() = locations.last()
    }

    sealed class Row {
        data class Header(val ruleId: String, val branchIndex: Int?, val label: String, val depth: Int) : Row()
        data class Action(val step: Step, val path: Path) : Row()
    }

    fun rows(steps: List<Step>): List<Row> = buildList { collect(this, steps, Owner.Top, emptyList()) }

    fun paths(steps: List<Step>): List<Path> = rows(steps).mapNotNull { it as? Row.Action }?.map { it.path } ?: emptyList()

    fun pathOf(steps: List<Step>, id: String): Path? = paths(steps).firstOrNull { it.id == id }

    fun flattenSteps(steps: List<Step>): List<Step> = buildList {
        fun visit(list: List<Step>) {
            list.forEach { step ->
                add(step)
                when (val a = step.action) {
                    is Action.IfElse -> {
                        a.branches.forEach { visit(it.steps) }
                        visit(a.elseSteps)
                    }
                    is Action.Loop -> visit(a.body)
                    else -> Unit
                }
            }
        }
        visit(steps)
    }

    fun duplicateIds(steps: List<Step>): Set<String> {
        val seen = HashSet<String>(); val dup = HashSet<String>()
        flattenSteps(steps).forEach { if (!seen.add(it.id)) dup += it.id }
        return dup
    }

    fun ensureUniqueIds(steps: List<Step>): List<Step> {
        val used = HashSet<String>()
        fun list(items: List<Step>): List<Step> = items.map { step ->
            var id = step.id
            while (!used.add(id)) id = java.util.UUID.randomUUID().toString()
            val action = when (val a = step.action) {
                is Action.IfElse -> a.copy(
                    branches = a.branches.map { b -> b.copy(steps = list(b.steps)) },
                    elseSteps = list(a.elseSteps)
                )
                is Action.Loop -> a.copy(body = list(a.body))
                else -> a
            }
            step.copy(id = id, action = action)
        }
        return list(steps)
    }

    fun append(steps: List<Step>, step: Step): List<Step> = steps + step

    fun insertAfter(steps: List<Step>, path: Path, step: Step): List<Step> =
        updateAtPath(steps, path) { list, loc ->
            list.toMutableList().also { it.add((loc.index + 1).coerceAtMost(it.size), step) }
        }

    fun replace(steps: List<Step>, path: Path, step: Step): List<Step> =
        updateAtPath(steps, path) { list, loc -> list.toMutableList().also { it[loc.index] = step } }

    fun update(steps: List<Step>, path: Path, transform: (Step) -> Step): List<Step> =
        updateAtPath(steps, path) { list, loc -> list.toMutableList().also { it[loc.index] = transform(it[loc.index]) } }

    fun remove(steps: List<Step>, path: Path): List<Step> =
        updateAtPath(steps, path) { list, loc -> list.toMutableList().also { it.removeAt(loc.index) } }

    fun move(steps: List<Step>, path: Path, delta: Int): List<Step> {
        val target = path.index + delta
        return updateAtPath(steps, path) { list, loc ->
            if (target !in list.indices) list else list.toMutableList().also {
                val moved = it.removeAt(loc.index)
                it.add(target, moved)
            }
        }
    }

    fun removeById(steps: List<Step>, id: String): List<Step> {
        val path = pathOf(steps, id) ?: return steps
        return remove(steps, path)
    }

    fun moveById(steps: List<Step>, id: String, delta: Int): List<Step> {
        val path = pathOf(steps, id) ?: return steps
        return move(steps, path, delta)
    }

    fun updateById(steps: List<Step>, id: String, transform: (Step) -> Step): List<Step> {
        val path = pathOf(steps, id) ?: return steps
        return update(steps, path, transform)
    }

    fun findById(steps: List<Step>, id: String): Step? {
        val path = pathOf(steps, id) ?: return null
        return ownerOf(steps, path).getOrNull(path.index)
    }

    private fun collect(out: MutableList<Row>, steps: List<Step>, owner: Owner, prefix: List<Location>) {
        steps.forEachIndexed { idx, step ->
            val path = Path(prefix + Location(owner, idx, step.id))
            out += Row.Action(step, path)
            when (val a = step.action) {
                is Action.IfElse -> {
                    a.branches.forEachIndexed { bIdx, b ->
                        out += Row.Header(step.id, bIdx, "SE: ${describeCondition(b.condition) ?: "condição"}", path.depth)
                        collect(out, b.steps, Owner.Branch(step.id, bIdx), path.locations)
                    }
                    out += Row.Header(step.id, null, "SENÃO", path.depth)
                    collect(out, a.elseSteps, Owner.Else(step.id), path.locations)
                }
                is Action.Loop -> {
                    val cond = describeCondition(a.condition) ?: "condição"
                    val detail = when (a.mode) {
                        com.breasyclick.model.LoopMode.UNTIL -> "ATÉ $cond"
                        com.breasyclick.model.LoopMode.WHILE -> "ENQUANTO $cond"
                        com.breasyclick.model.LoopMode.TIMES -> "${a.times} vez(es)"
                        com.breasyclick.model.LoopMode.DURATION -> "por ${a.timeoutMs / 1000}s"
                        com.breasyclick.model.LoopMode.FOREVER -> "sem fim"
                    }
                    out += Row.Header(step.id, -1, "REPETIR $detail (corpo)", path.depth)
                    collect(out, a.body, Owner.LoopBody(step.id), path.locations)
                }
                else -> Unit
            }
        }
    }

    private fun describeCondition(c: com.breasyclick.model.Condition): String? = when (c) {
        is com.breasyclick.model.Condition.TextAppear -> "aparecer \"${c.query.value}\""
        is com.breasyclick.model.Condition.TextDisappear -> "sumir \"${c.query.value}\""
        is com.breasyclick.model.Condition.Compare -> "comparar ${c.left}"
        is com.breasyclick.model.Condition.Delay -> "esperar ${c.ms} ms"
        com.breasyclick.model.Condition.None -> null
    }

    private fun childrenOf(step: Step, owner: Owner): List<Step>? = when (owner) {
        is Owner.Branch -> (step.action as? Action.IfElse)?.branches?.getOrNull(owner.branchIndex)?.steps
        is Owner.Else -> (step.action as? Action.IfElse)?.elseSteps
        is Owner.LoopBody -> (step.action as? Action.Loop)?.body
        Owner.Top -> null
    }

    private fun withChildren(step: Step, owner: Owner, children: List<Step>): Step? {
        val action = when (owner) {
            is Owner.Branch -> {
                val ifElse = step.action as? Action.IfElse ?: return null
                val branches = ifElse.branches.toMutableList()
                val b = branches.getOrNull(owner.branchIndex) ?: return null
                branches[owner.branchIndex] = b.copy(steps = children)
                ifElse.copy(branches = branches)
            }
            is Owner.Else -> (step.action as? Action.IfElse)?.copy(elseSteps = children) ?: return null
            is Owner.LoopBody -> (step.action as? Action.Loop)?.copy(body = children) ?: return null
            Owner.Top -> return null
        }
        return step.copy(action = action)
    }

    private fun ownerOf(steps: List<Step>, path: Path): List<Step> {
        var current = steps
        for (i in 0 until path.locations.lastIndex) {
            val loc = path.locations[i]
            val step = current.getOrNull(loc.index) ?: return emptyList()
            current = childrenOf(step, path.locations[i + 1].owner) ?: return emptyList()
        }
        return current
    }

    private fun updateAtPath(steps: List<Step>, path: Path, edit: (List<Step>, Location) -> List<Step>): List<Step> {
        fun rewrite(list: List<Step>, depth: Int): List<Step> {
            val loc = path.locations[depth]
            if (depth == path.locations.lastIndex) {
                if (loc.index !in list.indices || list[loc.index].id != loc.id) return list
                return edit(list, loc)
            }
            val step = list.getOrNull(loc.index) ?: return list
            if (step.id != loc.id) return list
            val owner = path.locations[depth + 1].owner
            val child = childrenOf(step, owner) ?: return list
            val updatedChild = rewrite(child, depth + 1)
            if (updatedChild === child) return list
            val updatedStep = withChildren(step, owner, updatedChild) ?: return list
            return list.toMutableList().also { it[loc.index] = updatedStep }
        }
        return rewrite(steps, 0)
    }
}
