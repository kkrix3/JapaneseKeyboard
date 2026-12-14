package com.kazumaproject.markdownhelperkeyboard.database

import androidx.sqlite.db.SupportSQLiteDatabase

/** Reconstructs the pre-53 learning tables when a migration fixture starts from a fresh Room database. */
internal fun SupportSQLiteDatabase.restoreVersion52LearningSchema() {
    execSQL("DROP TABLE learn_event_seq_meta")
    execSQL("DROP TABLE learn_bigram_table")
    for (column in listOf("baseScore", "explicitCount", "penaltyCount", "isManualScore", "lastUsedEventSeq")) {
        execSQL("ALTER TABLE learn_table DROP COLUMN $column")
    }
}
