package dev.haider.resona

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONObject

// Keep the original SharedPreferences JSON untouched as the migration rollback copy.
class LibraryDatabase(private val app: Context) : SQLiteOpenHelper(app, "tracks.db", null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE tracks (identity TEXT PRIMARY KEY, data TEXT NOT NULL)")
        db.execSQL("CREATE TABLE roots (uri TEXT PRIMARY KEY, name TEXT, recursive INTEGER, status TEXT, durable INTEGER, writable INTEGER)")
        db.execSQL("CREATE TABLE state (key TEXT PRIMARY KEY, value TEXT)")
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    private fun SQLiteDatabase.put(records: List<Record>) {
        if (records.isEmpty()) return
        compileStatement("UPDATE tracks SET data=? WHERE identity=?").use { stmt ->
            records.forEach {
                val data = it.encode()
                stmt.bindString(1, data)
                stmt.bindString(2, it.key)
                if (stmt.executeUpdateDelete() == 0)
                    execSQL("INSERT INTO tracks VALUES(?,?)", arrayOf(it.key, data))
            }
        }
    }
    private fun transaction(block: SQLiteDatabase.() -> Unit) {
        val db = writableDatabase
        db.beginTransaction()
        try { db.block(); db.setTransactionSuccessful() } finally { db.endTransaction() }
    }
    fun load(identity: (String) -> String): LibraryIndex {
        val db = writableDatabase
        if (!db.rawQuery("SELECT 1 FROM state WHERE key='migrated'", null).use { it.moveToFirst() }) {
            val old = app.getSharedPreferences("library", 0).getString("songs", "[]")!!
            val migrated = migrateLibrary(old, identity)
            transaction {
                put(migrated)
                execSQL("INSERT INTO state VALUES ('migrated','1')")
            }
        }
        return LibraryIndex(db.rawQuery("SELECT identity,data FROM tracks ORDER BY rowid", null).use { c ->
            buildList { while (c.moveToNext()) add(Record.decode(c.getString(0), JSONObject(c.getString(1)))) }
        })
    }

    fun roots() = readableDatabase.rawQuery("SELECT * FROM roots ORDER BY rowid", null).use { c ->
        buildList { while (c.moveToNext()) add(Source(c.getString(0), c.getString(1), c.getInt(2) != 0,
            c.getString(3), c.getInt(4) != 0, c.getInt(5) != 0)) }
    }
    fun save(records: List<Record>, source: Source? = null, remove: String? = null) = transaction {
        put(records)
        source?.let { execSQL("INSERT OR REPLACE INTO roots VALUES(?,?,?,?,?,?)",
            arrayOf<Any>(it.uri, it.name, if (it.recursive) 1 else 0, it.status, if (it.durable) 1 else 0,
                if (it.writable) 1 else 0)) }
        if (remove != null) delete("roots", "uri=?", arrayOf(remove))
    }
}
