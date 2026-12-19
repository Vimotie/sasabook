package com.example.audiobook

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionToken
import androidx.room.Room
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import java.io.File

private val MIGRATION_1_2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        var has = false
        db.query("PRAGMA table_info(Note)").use { c ->
            val i = c.getColumnIndex("name")
            while (c.moveToNext()) if (c.getString(i) == "quote") has = true
        }
        if (!has) db.execSQL("ALTER TABLE Note ADD COLUMN quote TEXT NOT NULL DEFAULT ''")
    }
}

class App : Application() {
    lateinit var repo: Repo
    override fun onCreate() {
        super.onCreate()
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching { File(filesDir, "crash.txt").writeText(android.util.Log.getStackTraceString(e)) }
            prev?.uncaughtException(t, e)
        }
        PlayerHolder.init(this)
        repo = Repo(this, Room.databaseBuilder(this, AppDb::class.java, "audiobook.db")
            .addMigrations(MIGRATION_1_2)
            .fallbackToDestructiveMigration()
            .build().dao())
    }
}

object PlayerHolder {
    lateinit var player: ExoPlayer
    private var controller: Any? = null

    fun init(ctx: Context) {
        player = ExoPlayer.Builder(ctx)
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(), true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .setSeekBackIncrementMs(15_000)
            .setSeekForwardIncrementMs(15_000)
            .build()
    }

    /** Подключаем контроллер, чтобы система показывала уведомление и работала в фоне. */
    fun bind(ctx: Context) {
        if (controller != null) return
        val app = ctx.applicationContext
        controller = MediaController.Builder(app, SessionToken(app, ComponentName(app, PlaybackService::class.java))).buildAsync()
    }
}

class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null
    override fun onCreate() {
        super.onCreate()
        session = MediaSession.Builder(this, PlayerHolder.player).build()
    }
    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session
    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = PlayerHolder.player
        if (!p.playWhenReady || p.mediaItemCount == 0) stopSelf()
    }
    override fun onDestroy() {
        session?.release(); session = null
        super.onDestroy()
    }
}
