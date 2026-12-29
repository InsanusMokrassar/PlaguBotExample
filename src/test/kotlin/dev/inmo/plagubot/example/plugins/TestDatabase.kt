package dev.inmo.plagubot.example.plugins

import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import kotlin.io.path.createTempFile
import kotlin.io.path.deleteIfExists

/** Shares one SQLite file across the transactions in [block] and removes it even if the test fails. */
internal suspend fun withTestDatabase(block: suspend (Database) -> Unit) {
    val file = createTempFile(
        prefix = "plagubot-",
        suffix = ".sqlite",
    )

    try {
        val database = Database.connect(
            url = "jdbc:sqlite:$file",
            driver = "org.sqlite.JDBC",
        )
        try {
            block(database)
        } finally {
            TransactionManager.closeAndUnregister(database = database)
        }
    } finally {
        file.deleteIfExists()
    }
}
