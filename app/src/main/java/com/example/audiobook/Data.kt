package com.example.audiobook

import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Entity data class Book(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String = "Новая книга",
    val author: String = "",
    val textLen: Int = 0,
    val speed: Float = 1f,
    val posMs: Long = 0,
    val totalMs: Long = 0,
    val lastOpened: Long = 0,
    val created: Long = System.currentTimeMillis()
)

@Entity(indices = [Index("bookId")]) data class Track(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val bookId: Long, val idx: Int, val uri: String, val name: String, val durMs: Long
)

@Entity(indices = [Index("bookId")]) data class Note(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val bookId: Long, val charOffset: Int, val ms: Long, val text: String,
    val quote: String = "",
    val created: Long = System.currentTimeMillis()
)

@Entity(indices = [Index("bookId")]) data class Anchor(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val bookId: Long, val ms: Long, val charOffset: Int
)

@Entity(indices = [Index("bookId")]) data class Session(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val bookId: Long, val start: Long, val durMs: Long, val fromMs: Long, val toMs: Long
)

@Dao interface LibDao {
    @Query("SELECT * FROM Book ORDER BY lastOpened DESC, created DESC") fun books(): Flow<List<Book>>
    @Query("SELECT * FROM Book WHERE id=:id") suspend fun book(id: Long): Book?
    @Query("SELECT * FROM Book WHERE id=:id") fun bookFlow(id: Long): Flow<Book?>
    @Insert suspend fun insert(b: Book): Long
    @Update suspend fun update(b: Book)
    @Query("DELETE FROM Book WHERE id=:id") suspend fun deleteBook(id: Long)
    @Query("UPDATE Book SET posMs=:pos, lastOpened=:t WHERE id=:id") suspend fun savePos(id: Long, pos: Long, t: Long)
    @Query("UPDATE Book SET speed=:s WHERE id=:id") suspend fun saveSpeed(id: Long, s: Float)
    @Query("UPDATE Book SET totalMs=:t WHERE id=:id") suspend fun saveTotal(id: Long, t: Long)
    @Query("UPDATE Book SET textLen=:n WHERE id=:id") suspend fun saveTextLen(id: Long, n: Int)

    @Query("SELECT * FROM Track WHERE bookId=:id ORDER BY idx") fun tracks(id: Long): Flow<List<Track>>
    @Query("SELECT * FROM Track WHERE bookId=:id ORDER BY idx") suspend fun tracksNow(id: Long): List<Track>
    @Insert suspend fun insertTrack(t: Track)
    @Update suspend fun updateTrack(t: Track)
    @Query("DELETE FROM Track WHERE id=:id") suspend fun deleteTrack(id: Long)
    @Query("DELETE FROM Track WHERE bookId=:id") suspend fun deleteTracks(id: Long)

    @Query("SELECT * FROM Note WHERE bookId=:id ORDER BY ms") fun notes(id: Long): Flow<List<Note>>
    @Insert suspend fun insertNote(n: Note)
    @Query("SELECT * FROM Note WHERE bookId=:id ORDER BY ms") suspend fun notesNow(id: Long): List<Note>
    @Query("DELETE FROM Note WHERE id=:id") suspend fun deleteNote(id: Long)
    @Query("DELETE FROM Note WHERE bookId=:id") suspend fun deleteNotes(id: Long)

    @Query("SELECT * FROM Anchor WHERE bookId=:id") fun anchors(id: Long): Flow<List<Anchor>>
    @Insert suspend fun insertAnchor(a: Anchor)
    @Query("DELETE FROM Anchor WHERE id=:id") suspend fun deleteAnchor(id: Long)
    @Query("SELECT * FROM Anchor WHERE bookId=:id") suspend fun anchorsNow(id: Long): List<Anchor>
    @Query("DELETE FROM Anchor WHERE bookId=:id") suspend fun deleteAnchors(id: Long)

    @Query("SELECT * FROM Session WHERE bookId=:id ORDER BY start DESC LIMIT 200") fun sessions(id: Long): Flow<List<Session>>
    @Insert suspend fun insertSession(s: Session)
    @Query("DELETE FROM Session WHERE bookId=:id") suspend fun deleteSessions(id: Long)
}

@Database(entities = [Book::class, Track::class, Note::class, Anchor::class, Session::class], version = 2, exportSchema = false)
abstract class AppDb : RoomDatabase() { abstract fun dao(): LibDao }
