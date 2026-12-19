package com.daraza.app.domain.repository

/** Small key/value facts about the local database itself (not user financial data). */
interface AppMetaRepository {
    suspend fun get(name: String): String?

    /** Stores [value] only if [name] has no value yet. Returns true when a value was written. */
    suspend fun putIfAbsent(name: String, value: String): Boolean

    companion object Keys {
        /** The app stage whose schema first created this database. */
        const val DATABASE_ORIGIN_STAGE = "database_origin_stage"
    }
}
