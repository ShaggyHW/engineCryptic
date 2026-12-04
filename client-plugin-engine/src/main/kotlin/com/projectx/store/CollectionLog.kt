package com.projectx.store

import world.gregs.voidps.cache.Cache
import world.gregs.voidps.cache.type.data.DbRowType
import world.gregs.voidps.gameval.Gameval

/**
 * The rares of every boss, raid, slayer creature and clue tier, read from the game's own Collection Log: each boss's
 * uniques and pet, the rare slayer drops, and clue rewards such as Blood dye. The general clue rewards (firelighters,
 * teleport scrolls, god pages, sweets) and the slayer log's general drops (key halves, Ghostly essence, dragon eggs)
 * are left out: nearly every casket, and any slayer creature, gives some.
 */
internal object CollectionLog {
    val LOGS = listOf("collection_log_bosses", "collection_log_slayer", "collection_log_cluescrolls")
    val LEFT_OUT = listOf("collection_cluescroll_general", "collection_slayer_general")
    private const val COLLECTIONS_COLUMN = 7
    private const val ITEMS_COLUMN = 13

    private val items: Set<Int> by lazy {
        itemsOf(LOGS.map { Cache.dbRow(row(it)) }, LEFT_OUT.map(::row).toSet(), Cache::dbRow)
    }

    private val byName: Map<String, Int> by lazy {
        items.mapNotNull { id -> Cache.obj(id)?.name?.let { it.lowercase() to id } }.toMap()
    }

    fun contains(itemId: Int): Boolean = itemId in items

    /** The id of the log item called [name], any case; null when no log item has that name. */
    fun idNamed(name: String): Int? = byName[name.trim().lowercase()]

    private fun row(name: String) = Gameval.requireId(Gameval.DBROW, name)

    fun itemsOf(logs: List<DbRowType?>, leftOut: Set<Int>, row: (Int) -> DbRowType?): Set<Int> = buildSet {
        for (log in logs) {
            val collections = log?.column(COLLECTIONS_COLUMN) ?: continue
            for (i in 0 until collections.tupleCount) {
                val collection = collections.int(i)
                if (collection in leftOut) continue
                val items = row(collection)?.column(ITEMS_COLUMN) ?: continue
                for (j in 0 until items.tupleCount) add(items.int(j))
            }
        }
    }
}
