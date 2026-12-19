package com.daraza.app.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Key/value bookkeeping about the database. It keeps the Stage 1 schema non-empty and
 * real (Room requires at least one entity) without pre-empting the lending schema,
 * which arrives with Stage 2/3.
 */
@Entity(tableName = "app_meta")
data class AppMetaEntity(
    @PrimaryKey val name: String,
    val value: String,
)
