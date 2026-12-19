package com.daraza.app.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

@Dao
interface AppMetaDao {
    @Query("SELECT value FROM app_meta WHERE name = :name")
    suspend fun get(name: String): String?

    /** Returns the new row id, or -1 if [entity] already existed and was left untouched. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfAbsent(entity: AppMetaEntity): Long
}
