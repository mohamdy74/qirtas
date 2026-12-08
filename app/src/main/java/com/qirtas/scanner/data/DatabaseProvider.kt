package com.qirtas.scanner.data

import android.content.Context
import androidx.room.Room

/** Local-only Room database. No cloud, no sync. */
object DatabaseProvider {
    @Volatile
    private var instance: ScannerDatabase? = null

    fun get(context: Context): ScannerDatabase =
        instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(
                context.applicationContext,
                ScannerDatabase::class.java,
                "qirtas.db"
            )
                // P0-1: real migration only. A destructive fallback would
                // wipe the whole library (documents, pages, OCR text, tags)
                // on any schema upgrade — never acceptable.
                .addMigrations(MIGRATION_6_7)
                .build().also { instance = it }
        }
}
