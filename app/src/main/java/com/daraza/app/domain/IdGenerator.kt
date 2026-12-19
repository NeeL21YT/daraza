package com.daraza.app.domain

import java.util.UUID

/** Source of stable identifiers; injectable so tests can be fully deterministic. */
fun interface IdGenerator {
    fun newId(): String

    companion object {
        val Uuid = IdGenerator { UUID.randomUUID().toString() }
    }
}
