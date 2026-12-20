package com.daraza.app.data

import android.content.Context
import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.daraza.app.data.local.DarazaDatabase
import com.daraza.app.data.local.DarazaMigrations
import com.daraza.app.data.repository.RoomAppMetaRepository
import com.daraza.app.data.repository.RoomLendingRepositories
import com.daraza.app.domain.error.getOrThrow
import com.daraza.app.domain.model.InterestCalculationType
import com.daraza.app.domain.model.InterestConfiguration
import com.daraza.app.domain.model.InterestRatePeriod
import com.daraza.app.domain.model.LoanStatus
import com.daraza.app.domain.model.LoanType
import com.daraza.app.domain.model.Money
import com.daraza.app.domain.model.NewBorrower
import com.daraza.app.domain.model.NewLoan
import com.daraza.app.domain.model.NewRepayment
import com.daraza.app.domain.model.PaymentMethod
import com.daraza.app.domain.repository.AppMetaRepository
import java.io.File
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Migration and durability tests on a real file-based SQLite database (the closest thing to the app being killed and reopened).
 */
@RunWith(AndroidJUnit4::class)
class MigrationAndPersistenceTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val clock: Clock = Clock.fixed(Instant.parse("2027-12-31T06:30:00Z"), ZoneId.of("Asia/Kolkata"))
    private val name = "daraza-migration-test.db"

    @get:Rule val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), DarazaDatabase::class.java)

    @After fun cleanUp() { context.deleteDatabase(name); context.deleteDatabase("daraza-persist-test.db") }

    private fun open(file: String): DarazaDatabase =
        DarazaDatabase.configure(Room.databaseBuilder(context, DarazaDatabase::class.java, file)).build()

    // ------------------------------------------------------------ migration 1 -> 2
    @Test fun migration1To2KeepsStage1DataAndAddsTheLendingSchema() {
        helper.createDatabase(name, 1).apply {
            execSQL("INSERT INTO app_meta (name, value) VALUES ('database_origin_stage', '1'), ('custom', 'kept')")
            close()
        }
        // runMigrationsAndValidate checks the migrated schema is IDENTICAL to schemas/.../2.json
        val db = helper.runMigrationsAndValidate(name, 2, true, DarazaMigrations.MIGRATION_1_2)

        db.query("SELECT name, value FROM app_meta ORDER BY name").use {
            assertEquals(2, it.count)
            it.moveToFirst(); assertEquals("custom", it.getString(0)); assertEquals("kept", it.getString(1))
            it.moveToNext(); assertEquals("database_origin_stage", it.getString(0)); assertEquals("1", it.getString(1))
        }
        val tables = db.query("SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' AND name NOT LIKE 'room_%' AND name != 'android_metadata'")
            .use { c -> generateSequence { if (c.moveToNext()) c.getString(0) else null }.toSet() }
        assertEquals(
            setOf("app_meta", "borrowers", "interest_configurations", "loans", "loan_interest_configurations", "repayments", "financial_transactions"),
            tables,
        )
        val triggers = db.query("SELECT name FROM sqlite_master WHERE type='trigger'").use { c -> generateSequence { if (c.moveToNext()) c.getString(0) else null }.toSet() }
        assertTrue(triggers.containsAll(setOf("trg_financial_transactions_no_update", "trg_financial_transactions_no_delete", "trg_repayments_no_delete", "trg_repayments_immutable", "trg_repayments_reverse_once")))
        db.close()
    }

    @Test fun aMigratedDatabaseEnforcesTheSameRulesAsAFreshOne() {
        helper.createDatabase(name, 1).close()
        val migrated = helper.runMigrationsAndValidate(name, 2, true, DarazaMigrations.MIGRATION_1_2)
        migrated.close()

        // reopen through Room (real app path) and exercise a full flow
        val db = open(name)
        val repos = RoomLendingRepositories(db, clock)
        runBlocking {
            val b = repos.borrowers.createBorrower(NewBorrower("Migrated")).getOrThrow()
            val c = repos.interest.createConfiguration(
                InterestConfiguration("", InterestCalculationType.SIMPLE, BigDecimal("4"), InterestRatePeriod.MONTHLY, effectiveDate = LocalDate.parse("2027-01-01"), createdAt = clock.instant()),
            ).getOrThrow()
            val loan = repos.loans.createLoan(NewLoan(b.id, Money(1_000_000), LocalDate.parse("2027-01-01"), LoanType.OPEN_ENDED, null, c.id)).getOrThrow()
            repos.repayments.recordRepayment(NewRepayment(loan.id, Money(200_000), LocalDate.parse("2027-02-01"), PaymentMethod.CASH)).getOrThrow()
            val tx = repos.loans.getTransactions(loan.id).getOrThrow().first()
            try {
                db.openHelper.writableDatabase.execSQL("DELETE FROM financial_transactions WHERE id = ?", arrayOf(tx.id))
                fail("append-only trigger must exist after migration")
            } catch (_: android.database.sqlite.SQLiteException) { }
            try {
                db.openHelper.writableDatabase.execSQL("DELETE FROM borrowers WHERE id = ?", arrayOf(b.id))
                fail("foreign key must exist after migration")
            } catch (_: android.database.sqlite.SQLiteException) { }
        }
        db.close()
    }

    // ------------------------------------------------------------ migration 2 -> 3 (Stage 4: conversations)
    @Test fun migration2To3KeepsEveryLendingRowAndAddsConversationTables() {
        helper.createDatabase(name, 2).apply {
            execSQL("INSERT INTO app_meta (name, value) VALUES ('database_origin_stage', '1')")
            execSQL("INSERT INTO borrowers (id, name, created_at, updated_at, is_archived) VALUES ('b1', 'Rahul', 1, 1, 0)")
            execSQL("INSERT INTO interest_configurations (id, calculation_type, rate, rate_period, day_count_convention, compounding_frequency, repayment_allocation, overdue_rate_enabled, effective_date, created_at) VALUES ('c1', 'SIMPLE', '2', 'MONTHLY', 'THIRTY_360', 'NONE', 'INTEREST_FIRST', 0, '2027-01-01', 1)")
            execSQL("INSERT INTO loans (id, borrower_id, principal_paise, currency_code, lending_date, loan_type, interest_configuration_id, status, created_at, updated_at, version) VALUES ('l1', 'b1', 500000, 'INR', '2027-01-01', 'OPEN_ENDED', 'c1', 'ACTIVE', 1, 1, 0)")
            close()
        }
        val db = helper.runMigrationsAndValidate(name, 3, true, DarazaMigrations.MIGRATION_2_3) // validates against schemas/.../3.json
        db.query("SELECT principal_paise FROM loans WHERE id='l1'").use { it.moveToFirst(); assertEquals(500_000L, it.getLong(0)) }
        db.query("SELECT name FROM borrowers").use { it.moveToFirst(); assertEquals("Rahul", it.getString(0)) }
        val tables = db.query("SELECT name FROM sqlite_master WHERE type='table'").use { c -> generateSequence { if (c.moveToNext()) c.getString(0) else null }.toSet() }
        assertTrue(tables.containsAll(setOf("conversations", "conversation_messages")))
        db.close()
    }

    @Test fun aV1DatabaseUpgradesThroughEveryStepToTheCurrentVersion() {
        helper.createDatabase(name, 1).apply { execSQL("INSERT INTO app_meta (name, value) VALUES ('keep', 'me')"); close() }
        helper.runMigrationsAndValidate(name, 4, true, *DarazaMigrations.ALL).close()
        val db = open(name)
        assertEquals("me", runBlocking { db.appMetaDao().get("keep") })
        db.close()
    }

    @Test fun migration3To4KeepsAllRowsAndAddsInterestBasis() {
        helper.createDatabase(name, 3).apply {
            execSQL("INSERT INTO borrowers (id, name, created_at, updated_at, is_archived) VALUES ('b1', 'Laxmi', 1, 1, 0)")
            execSQL("INSERT INTO interest_configurations (id, calculation_type, rate, rate_period, day_count_convention, compounding_frequency, repayment_allocation, overdue_rate_enabled, effective_date, created_at) VALUES ('c1', 'SIMPLE', '6', 'MONTHLY', 'THIRTY_360', 'NONE', 'INTEREST_FIRST', 0, '2027-01-01', 1)")
            execSQL("INSERT INTO loans (id, borrower_id, principal_paise, currency_code, lending_date, loan_type, interest_configuration_id, status, created_at, updated_at, version) VALUES ('l1', 'b1', 500000, 'INR', '2027-01-01', 'OPEN_ENDED', 'c1', 'ACTIVE', 1, 1, 0)")
            close()
        }
        val db = helper.runMigrationsAndValidate(name, 4, true, DarazaMigrations.MIGRATION_3_4)
        db.query("SELECT interest_basis FROM interest_configurations WHERE id='c1'").use {
            assertTrue(it.moveToFirst())
            assertEquals("REMAINING_PRINCIPAL", it.getString(0))
        }
        db.query("SELECT principal_paise FROM loans WHERE id='l1'").use {
            assertTrue(it.moveToFirst())
            assertEquals(500_000L, it.getLong(0))
        }
        db.close()
    }

    @Test fun aMigrationExistsForEverySchemaVersionStep() {
        val steps = DarazaMigrations.ALL.map { it.startVersion to it.endVersion }
        assertEquals(listOf(1 to 2, 2 to 3, 3 to 4), steps)
    }

    @Test fun theDatabaseNeverFallsBackToDestructiveMigration() {
        // Opening a v1 file WITHOUT the migration must fail loudly instead of silently wiping data.
        helper.createDatabase(name, 1).apply { execSQL("INSERT INTO app_meta (name, value) VALUES ('x', 'precious')"); close() }
        val db = Room.databaseBuilder(context, DarazaDatabase::class.java, name).build() // deliberately no migrations
        try {
            db.openHelper.writableDatabase
            fail("expected a missing-migration error, not a silent wipe")
        } catch (e: IllegalStateException) {
            assertTrue(e.message.orEmpty().contains("migration", ignoreCase = true))
        } finally { db.close() }
        // data is still there for a correct upgrade
        val ok = helper.runMigrationsAndValidate(name, 2, true, DarazaMigrations.MIGRATION_1_2)
        ok.query("SELECT value FROM app_meta WHERE name='x'").use { it.moveToFirst(); assertEquals("precious", it.getString(0)) }
        ok.close()
    }

    // ------------------------------------------------------------ persistence after restart
    @Test fun everythingSurvivesClosingAndReopeningTheDatabase() {
        val file = "daraza-persist-test.db"
        var loanId = ""; var repaymentId = ""
        val first = open(file)
        runBlocking {
            val repos = RoomLendingRepositories(first, clock)
            val b = repos.borrowers.createBorrower(NewBorrower("Persistent Priya", phoneNumber = "+91 98765 43210")).getOrThrow()
            val c = repos.interest.createConfiguration(
                InterestConfiguration("", InterestCalculationType.SIMPLE, BigDecimal("4"), InterestRatePeriod.MONTHLY, effectiveDate = LocalDate.parse("2027-01-01"), createdAt = clock.instant()),
            ).getOrThrow()
            loanId = repos.loans.createLoan(NewLoan(b.id, Money(1_000_000), LocalDate.parse("2027-01-01"), LoanType.OPEN_ENDED, null, c.id)).getOrThrow().id
            repaymentId = repos.repayments.recordRepayment(NewRepayment(loanId, Money(200_000), LocalDate.parse("2027-02-01"), PaymentMethod.UPI)).getOrThrow().id
            repos.borrowers.archiveBorrower(b.id).getOrThrow()
        }
        first.close() // "app killed"

        val second = open(file)
        runBlocking {
            val repos = RoomLendingRepositories(second, clock)
            val loan = repos.loans.getLoan(loanId).getOrThrow()
            assertEquals(Money(1_000_000), loan.principal)
            val repayment = repos.repayments.getRepayments(loanId).getOrThrow().single()
            assertEquals(repaymentId, repayment.id)
            assertEquals(40_000L, repayment.allocationToInterest.amountInPaise)
            assertEquals(160_000L, repayment.allocationToPrincipal.amountInPaise)
            assertTrue(repos.borrowers.getBorrower(loan.borrowerId).getOrThrow().isArchived)
            val balance = repos.loans.getLoanBalance(loanId, LocalDate.parse("2027-03-01")).getOrThrow()
            assertEquals(840_000L, balance.outstandingPrincipal.amountInPaise)
            assertEquals(33_600L, balance.totalInterest.amountInPaise)
            assertEquals(LoanStatus.ACTIVE, loan.status)
            assertEquals(3, repos.loans.getTransactions(loanId).getOrThrow().size)
            assertFalse(repos.repayments.getRepayments(loanId).getOrThrow().single().isReversed)
        }
        second.close()
    }

    @Test fun stage1AppMetaStillWorksThroughItsRepository() {
        val db = open(name)
        runBlocking {
            val repo = RoomAppMetaRepository(db.appMetaDao())
            assertTrue(repo.putIfAbsent(AppMetaRepository.DATABASE_ORIGIN_STAGE, "1"))
            assertFalse(repo.putIfAbsent(AppMetaRepository.DATABASE_ORIGIN_STAGE, "2"))
            assertEquals("1", repo.get(AppMetaRepository.DATABASE_ORIGIN_STAGE))
        }
        db.close()
    }
}
