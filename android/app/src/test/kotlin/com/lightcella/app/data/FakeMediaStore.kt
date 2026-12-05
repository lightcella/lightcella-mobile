package com.lightcella.app.data

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.Bundle

/**
 * MediaStore's files table in an in-memory SQLite database: the app's own selection runs on it as it would on a phone.
 * Each row is on a volume; `content://media/<volume>/file` lists that volume's.
 */
class FakeMediaStore : ContentProvider() {
    private val calls = mutableListOf<String>()
    private lateinit var db: SQLiteDatabase

    override fun onCreate(): Boolean {
        db = SQLiteDatabase.create(null)
        db.execSQL(
            "CREATE TABLE files (volume TEXT, _id INTEGER, _display_name TEXT, _size INTEGER, date_modified INTEGER, " +
                "date_added INTEGER, datetaken INTEGER, bucket_id INTEGER, bucket_display_name TEXT, " +
                "media_type INTEGER, generation_modified INTEGER, relative_path TEXT, _data TEXT, is_trashed INTEGER DEFAULT 0)",
        )
        return true
    }

    fun add(
        volume: String,
        values: ContentValues,
    ) {
        db.insert("files", null, ContentValues(values).apply { put("volume", volume) })
    }

    override fun call(
        method: String,
        arg: String?,
        extras: Bundle?,
    ): Bundle? {
        calls += method
        return Bundle().apply { putString("android.intent.extra.TEXT", "index-1") }
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor =
        db.query(
            "files",
            projection,
            "volume = ?" + (selection?.let { " AND ($it)" } ?: ""),
            arrayOf(uri.pathSegments[0]) + (selectionArgs ?: emptyArray()),
            null,
            null,
            "_id",
        )

    override fun getType(uri: Uri): String? = null

    override fun insert(
        uri: Uri,
        values: ContentValues?,
    ): Uri? = null

    override fun delete(
        uri: Uri,
        selection: String?,
        selectionArgs: Array<out String>?,
    ) = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ) = 0
}
