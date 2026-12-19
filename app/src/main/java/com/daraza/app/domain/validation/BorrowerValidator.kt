package com.daraza.app.domain.validation

import com.daraza.app.domain.error.DomainError
import com.daraza.app.domain.error.DomainResult
import com.daraza.app.domain.error.asFailure
import com.daraza.app.domain.error.asSuccess
import com.daraza.app.domain.model.NewBorrower

object BorrowerValidator {
    const val MAX_NAME_LENGTH = 200
    const val FIELD_NAME = "name"
    const val FIELD_PHONE = "phone"
    const val FIELD_EMAIL = "email"
    private val PHONE = Regex("""[0-9+()\-\s]{5,20}""")
    private val EMAIL = Regex("""[^@\s]+@[^@\s]+\.[^@\s]+""")

    /** Returns the borrower with trimmed text and blank optional fields turned into null. Duplicate names are allowed. */
    fun validate(input: NewBorrower): DomainResult<NewBorrower> {
        val name = input.name.trim()
        if (name.isEmpty()) return DomainError.InvalidBorrower("name cannot be empty", FIELD_NAME).asFailure()
        if (name.length > MAX_NAME_LENGTH) return DomainError.InvalidBorrower("name is too long", FIELD_NAME).asFailure()
        val phone = input.phoneNumber.clean()
        if (phone != null && !PHONE.matches(phone)) return DomainError.InvalidBorrower("phone number looks invalid", FIELD_PHONE).asFailure()
        val email = input.email.clean()
        if (email != null && !EMAIL.matches(email)) return DomainError.InvalidBorrower("email looks invalid", FIELD_EMAIL).asFailure()
        return NewBorrower(name, phone, email, input.address.clean(), input.notes.clean()).asSuccess()
    }

    private fun String?.clean(): String? = this?.trim()?.takeIf { it.isNotEmpty() }
}
