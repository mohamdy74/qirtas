package com.qirtas.scanner.data

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Update
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Local-only storage. No cloud, no sync, no account.
 * Files live in app-private internal storage; Room holds metadata + OCR text.
 */

@Entity(tableName = "folders")
data class Folder(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "documents")
data class Document(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val folderId: Long? = null,
    /** Ready preset used for this scan (DOCUMENT / RECEIPT / WHITEBOARD), if any. */
    val scanPreset: String? = null,
    /** Export resolution chosen by the ready preset (150 default, 200 receipt). */
    val exportDpi: Int = 150,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "pages",
    foreignKeys = [ForeignKey(
        entity = Document::class,
        parentColumns = ["id"],
        childColumns = ["docId"],
        onDelete = ForeignKey.CASCADE
    )],
    // P0-1/P2-c: the FK column needs an index (Room warns on every
    // build without it); added by the v6→v7 migration, never destructively.
    indices = [Index(value = ["docId"])]
)
data class Page(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val docId: Long,
    val orderIndex: Int,
    /** Relative path under the app-private documents dir. */
    val imagePath: String,
    val filter: String = "ORIGINAL",
    val ocrText: String = "",
    val ocrDone: Boolean = false,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "tags")
data class Tag(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String
)

@Entity(tableName = "document_tags", primaryKeys = ["docId", "tagId"])
data class DocumentTagCrossRef(val docId: Long, val tagId: Long)

/** Smart receipt mode (v1): one parsed expense per receipt. Amount/date/store come from ReceiptParser; the user confirms before saving. */
@Entity(tableName = "expenses")
data class Expense(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val docId: Long? = null,
    val storeName: String,
    val amount: Double,
    val currency: String = "EGP",
    /** ISO date yyyy-MM-dd when parsed, "" when unknown. */
    val date: String = "",
    val createdAt: Long = System.currentTimeMillis()
)

/** Phase 1: an imported PDF file (app-private storage; Room holds the record). */
@Entity(tableName = "pdf_files")
data class PdfFile(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    /** Relative file name under the app-private pdfs dir. */
    val fileName: String,
    val pageCount: Int,
    val sizeBytes: Long,
    val createdAt: Long = System.currentTimeMillis(),
    /**
     * Manual order for the files grid (drag-and-drop). New files get
     * sortOrder = creation time, so the default order is newest first.
     * reorderPdfs() reassigns (n-i)*1000 in the new order.
     */
    val sortOrder: Long = 0,
    /**
     * Trash bin (v1 batch 4): epoch millis when the file was moved to
     * the trash, null while it is live. Trashed files are purged
     * permanently 30 days after this timestamp.
     */
    val deletedAt: Long? = null
)

@Dao
interface ScannerDao {
    @Query("SELECT * FROM documents ORDER BY updatedAt DESC")
    suspend fun allDocuments(): List<Document>

    @Query("SELECT * FROM documents WHERE id = :id")
    suspend fun document(id: Long): Document?

    @Query("SELECT * FROM pages ORDER BY docId, orderIndex")
    suspend fun pagesOfAll(): List<Page>

    @Query("SELECT * FROM pages WHERE docId = :docId ORDER BY orderIndex")
    suspend fun pagesOf(docId: Long): List<Page>

    // F14: direct row lookup — pageById used to scan the whole pages
    // table (pagesOfAll + linear search) on every call, i.e. an N+1
    // scan on every OCR loop over N pages.
    @Query("SELECT * FROM pages WHERE id = :id")
    suspend fun page(id: Long): Page?

    @Query(
        """SELECT DISTINCT d.* FROM documents d
           LEFT JOIN pages p ON p.docId = d.id
           LEFT JOIN document_tags dt ON dt.docId = d.id
           LEFT JOIN tags t ON t.id = dt.tagId
           WHERE d.title LIKE '%' || :query || '%'
              OR p.ocrText LIKE '%' || :query || '%'
              OR t.name LIKE '%' || :query || '%'
           ORDER BY d.updatedAt DESC"""
    )
    suspend fun search(query: String): List<Document>

    @Query("SELECT * FROM folders ORDER BY name")
    suspend fun allFolders(): List<Folder>

    @Query("SELECT * FROM documents WHERE folderId = :folderId ORDER BY updatedAt DESC")
    suspend fun documentsInFolder(folderId: Long): List<Document>

    @Query("SELECT t.* FROM tags t INNER JOIN document_tags dt ON dt.tagId = t.id WHERE dt.docId = :docId ORDER BY t.name")
    suspend fun tagsOf(docId: Long): List<Tag>

    @Query("SELECT * FROM tags WHERE name = :name LIMIT 1")
    suspend fun tagByName(name: String): Tag?

    @Query("DELETE FROM document_tags WHERE docId = :docId AND tagId = :tagId")
    suspend fun deleteCrossRef(docId: Long, tagId: Long)

    @Query("DELETE FROM folders WHERE id = :id")
    suspend fun deleteFolder(id: Long)

    @Query("DELETE FROM tags WHERE id = :id")
    suspend fun deleteTag(id: Long)

    @Query("SELECT COUNT(*) FROM document_tags WHERE tagId = :tagId")
    suspend fun countCrossRefsForTag(tagId: Long): Int

    // ---- Smart receipt mode: expenses ----
    @Insert suspend fun insertExpense(expense: Expense): Long

    @Query("SELECT * FROM expenses ORDER BY createdAt DESC")
    suspend fun allExpenses(): List<Expense>

    @Query("DELETE FROM expenses WHERE id = :id")
    suspend fun deleteExpense(id: Long)

    @Insert suspend fun insertDocument(doc: Document): Long
    @Insert suspend fun insertPage(page: Page): Long
    @Insert suspend fun insertFolder(folder: Folder): Long
    @Insert suspend fun insertTag(tag: Tag): Long
    @Insert suspend fun insertCrossRef(ref: DocumentTagCrossRef)

    @Update suspend fun updateDocument(doc: Document)
    @Update suspend fun updatePage(page: Page)

    @Query("DELETE FROM documents WHERE id = :id")
    suspend fun deleteDocument(id: Long)

    /** Relative image paths currently referenced by persisted scan pages. */
    @Query("SELECT imagePath FROM pages")
    suspend fun allPageImagePaths(): List<String>

    // ---- Phase 1: PDF files ----
    @Query("SELECT * FROM pdf_files WHERE deletedAt IS NULL ORDER BY sortOrder DESC, createdAt DESC")
    suspend fun allPdfFiles(): List<PdfFile>

    @Query("SELECT * FROM pdf_files WHERE id = :id")
    suspend fun pdfFile(id: Long): PdfFile?

    @Query("SELECT * FROM pdf_files WHERE deletedAt IS NULL AND name LIKE '%' || :query || '%' ORDER BY sortOrder DESC, createdAt DESC")
    suspend fun searchPdfFiles(query: String): List<PdfFile>

    // ---- Trash bin (v1 batch 4) ----
    @Query("SELECT * FROM pdf_files WHERE deletedAt IS NOT NULL ORDER BY deletedAt DESC")
    suspend fun trashedPdfFiles(): List<PdfFile>

    @Query("DELETE FROM pdf_files WHERE deletedAt IS NOT NULL AND deletedAt < :before")
    suspend fun purgeTrash(before: Long)

    @Query("DELETE FROM pdf_files WHERE deletedAt IS NOT NULL")
    suspend fun emptyTrash()

    @Insert suspend fun insertPdfFile(file: PdfFile): Long
    @Update suspend fun updatePdfFile(file: PdfFile)

    @Query("DELETE FROM pdf_files WHERE id = :id")
    suspend fun deletePdfFile(id: Long)
}

@Database(
    entities = [Folder::class, Document::class, Page::class, Tag::class, DocumentTagCrossRef::class, PdfFile::class, Expense::class],
    version = 7,
    exportSchema = false
)
abstract class ScannerDatabase : RoomDatabase() {
    abstract fun dao(): ScannerDao
}

/**
 * P0-1: real migration, never destructive. v6→v7 only adds the
 * `index_pages_docId` index (P2-c). The database is unreleased, but
 * the debug build already carries user data, so an upgrade must never
 * wipe it — `fallbackToDestructiveMigration()` was removed.
 */
val MIGRATION_6_7 = object : Migration(6, 7) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_pages_docId` ON `pages` (`docId`)")
    }
}
