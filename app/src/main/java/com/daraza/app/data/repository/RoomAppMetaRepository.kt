package com.daraza.app.data.repository

import com.daraza.app.data.local.AppMetaDao
import com.daraza.app.data.local.AppMetaEntity
import com.daraza.app.domain.repository.AppMetaRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class RoomAppMetaRepository(
    private val dao: AppMetaDao,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : AppMetaRepository {

    override suspend fun get(name: String): String? =
        withContext(ioDispatcher) { dao.get(name) }

    override suspend fun putIfAbsent(name: String, value: String): Boolean =
        withContext(ioDispatcher) { dao.insertIfAbsent(AppMetaEntity(name, value)) != -1L }
}
