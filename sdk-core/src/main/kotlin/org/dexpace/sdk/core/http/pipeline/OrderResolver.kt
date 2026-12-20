/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline

import java.util.PriorityQueue

/**
 * Deterministic topological ordering resolver using Kahn's algorithm with a smallest-key
 * tie-breaker (SD-35, SD-38, PLUG-5, PLUG-6).
 *
 * Shared by both handler ordering (keyed by `(entryIndex, registrationSeq)`) and plugin `requires`
 * install ordering (keyed by `(entryIndex, 0)`).
 */
internal object OrderResolver {
    internal class Node<T>(
        val item: T,
        val pluginId: String?,
        val label: String,
        val entryIndex: Int,
        val regSeq: Int,
        val beforeIds: Set<String>,
        val afterIds: Set<String>,
    ) : Comparable<Node<*>> {
        override fun compareTo(other: Node<*>): Int {
            val c = entryIndex.compareTo(other.entryIndex)
            return if (c != 0) c else regSeq.compareTo(other.regSeq)
        }
    }

    internal class ResolvedEntry<T>(
        val item: T,
        val label: String,
        val reason: String,
    )

    internal class UnmatchedConstraint(
        val ownerLabel: String,
        val direction: String,
        val targetPluginId: String,
    ) {
        fun describe(): String = "$ownerLabel $direction $targetPluginId"
    }

    internal class Resolution<T>(
        val ordered: List<ResolvedEntry<T>>,
        val unmatched: List<UnmatchedConstraint>,
        val cycleMembers: List<String>,
    )

    /**
     * Resolves [nodes] using Kahn's algorithm, always dequeuing the ready node with the smallest
     * `(entryIndex, regSeq)` key.
     */
    internal fun <T> resolve(nodes: List<Node<T>>): Resolution<T> {
        if (nodes.isEmpty()) {
            return Resolution(emptyList(), emptyList(), emptyList())
        }
        val n = nodes.size
        val byPluginId = LinkedHashMap<String, MutableList<Int>>()
        for (i in 0 until n) {
            val pid = nodes[i].pluginId
            if (pid != null) {
                byPluginId.getOrPut(pid) { ArrayList() }.add(i)
            }
        }

        val adj = Array(n) { LinkedHashSet<Int>() }
        val inDegree = IntArray(n)
        val reasons = Array(n) { LinkedHashSet<String>() }
        val unmatched = ArrayList<UnmatchedConstraint>()

        buildGraph(nodes, byPluginId, adj, inDegree, reasons, unmatched)

        val ready = PriorityQueue<Int> { a, b -> nodes[a].compareTo(nodes[b]) }
        for (i in 0 until n) {
            if (inDegree[i] == 0) {
                ready.add(i)
            }
        }

        val ordered = ArrayList<ResolvedEntry<T>>(n)
        while (ready.isNotEmpty()) {
            val idx = ready.poll()
            val node = nodes[idx]
            val reason =
                if (reasons[idx].isEmpty()) {
                    "entry order"
                } else {
                    reasons[idx].joinToString(", ")
                }
            ordered.add(ResolvedEntry(node.item, node.label, reason))
            for (next in adj[idx]) {
                inDegree[next] -= 1
                if (inDegree[next] == 0) {
                    ready.add(next)
                }
            }
        }

        val cycleMembers =
            if (ordered.size < n) {
                // Kahn leaves every node downstream of a cycle unordered too; name only those on one.
                val unordered = BooleanArray(n) { inDegree[it] > 0 }
                (0 until n)
                    .filter { unordered[it] && reachesItself(it, adj, unordered) }
                    .map { nodes[it].label }
                    .sorted()
            } else {
                emptyList()
            }
        return Resolution(ordered, unmatched, cycleMembers)
    }

    /** Whether [start] lies on a cycle of edges among the [unordered] nodes. */
    private fun reachesItself(
        start: Int,
        adj: Array<LinkedHashSet<Int>>,
        unordered: BooleanArray,
    ): Boolean {
        val seen = BooleanArray(adj.size)
        val pending = ArrayDeque<Int>()
        pending.addAll(adj[start])
        while (pending.isNotEmpty()) {
            val next = pending.removeLast()
            if (next == start) {
                return true
            }
            if (unordered[next] && !seen[next]) {
                seen[next] = true
                pending.addAll(adj[next])
            }
        }
        return false
    }

    @Suppress("LongParameterList")
    private fun <T> buildGraph(
        nodes: List<Node<T>>,
        byPluginId: Map<String, List<Int>>,
        adj: Array<LinkedHashSet<Int>>,
        inDegree: IntArray,
        reasons: Array<LinkedHashSet<String>>,
        unmatched: MutableList<UnmatchedConstraint>,
    ) {
        for (i in nodes.indices) {
            val node = nodes[i]
            for (targetId in node.beforeIds) {
                val targets = byPluginId[targetId]
                if (targets == null) {
                    unmatched.add(UnmatchedConstraint(node.label, "before", targetId))
                } else {
                    reasons[i].add("constraint before $targetId")
                    for (t in targets) {
                        if (adj[i].add(t)) {
                            inDegree[t] += 1
                        }
                    }
                }
            }
            for (targetId in node.afterIds) {
                val targets = byPluginId[targetId]
                if (targets == null) {
                    unmatched.add(UnmatchedConstraint(node.label, "after", targetId))
                } else {
                    reasons[i].add("constraint after $targetId")
                    for (t in targets) {
                        if (adj[t].add(i)) {
                            inDegree[i] += 1
                        }
                    }
                }
            }
        }
    }
}
