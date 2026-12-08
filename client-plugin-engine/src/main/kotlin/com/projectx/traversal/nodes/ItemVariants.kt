package com.projectx.traversal.nodes

import com.projectx.util.FeatureIds
import world.gregs.voidps.gameval.Gameval

/**
 * Item ids that are one item for traversal: the same teleport ops behind several ids (tiers, cosmetic copies). Navpath
 * rows carry one id of the group; a requirement that accepts the whole group must let the node click whichever one the
 * account holds, or the route plans a teleport the node can never fire.
 */
object ItemVariants {
    /** Globetrotter arm guards: the cosmetic copy, then the 25/50/75 Defence tiers. */
    val GLOBETROTTER_ARM_GUARDS = arrayOf("trail17_gloves_tier0", "trail17_gloves_tier1", "trail17_gloves_tier2", "trail17_gloves_tier3")

    private val groups = FeatureIds("ItemVariants") {
        val out = HashMap<Int, IntArray>()
        for (names in listOf(GLOBETROTTER_ARM_GUARDS)) {
            val group = IntArray(names.size) { Gameval.requireId(Gameval.OBJ, names[it]) }
            for (id in group) out[id] = group
        }
        out
    }

    /** Every id interchangeable with [id], itself included; just [id] when it has no group. */
    fun of(id: Int): IntArray = groups.get()?.get(id) ?: intArrayOf(id)

    /** True when [candidate] is [id] or one of its variants. */
    fun matches(id: Int, candidate: Int): Boolean {
        if (candidate == id) return true
        return groups.get()?.get(id)?.contains(candidate) == true
    }
}
