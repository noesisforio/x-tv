package com.xlinetv.app.data

import android.content.Context
import java.io.File
import java.io.ObjectInputStream
import java.io.ObjectOutputStream
import java.util.concurrent.Executors

/**
 * Lightweight local browsing history store (persisted to internal storage, max 150 items).
 * Captures posts and videos viewed on TV since X.com does not provide native watch history.
 */
class HistoryStore(context: Context) {

    private val file = File(context.filesDir, "view_history_v1.bin")
    private val io = Executors.newSingleThreadExecutor()
    private val lock = Any()
    private val entries = ArrayList<TweetItem>()
    private var loaded = false

    private fun ensureLoadedLocked() {
        if (loaded) return
        loaded = true
        if (!file.exists()) return
        try {
            ObjectInputStream(file.inputStream().buffered()).use { ois ->
                @Suppress("UNCHECKED_CAST")
                val list = ois.readObject() as? List<TweetItem>
                if (list != null) {
                    entries.clear()
                    entries.addAll(list.take(MAX_ITEMS))
                }
            }
        } catch (_: Exception) {
            // Schema changed or corrupt cache: gracefully start fresh
            try {
                file.delete()
            } catch (_: Exception) {
            }
        }
    }

    fun getAll(): List<TweetItem> = synchronized(lock) {
        ensureLoadedLocked()
        ArrayList(entries)
    }

    fun record(tweet: TweetItem) {
        if (tweet.id.isBlank()) return
        val snapshot: List<TweetItem> = synchronized(lock) {
            ensureLoadedLocked()
            entries.removeAll { it.id == tweet.id }
            entries.add(0, tweet)
            while (entries.size > MAX_ITEMS) {
                entries.removeAt(entries.lastIndex)
            }
            ArrayList(entries)
        }
        persistAsync(snapshot)
    }

    fun remove(tweetId: String) {
        val snapshot: List<TweetItem> = synchronized(lock) {
            ensureLoadedLocked()
            if (!entries.removeAll { it.id == tweetId }) return
            ArrayList(entries)
        }
        persistAsync(snapshot)
    }

    fun clear() {
        synchronized(lock) {
            ensureLoadedLocked()
            entries.clear()
        }
        io.execute {
            try {
                if (file.exists()) file.delete()
            } catch (_: Exception) {
            }
        }
    }

    private fun persistAsync(snapshot: List<TweetItem>) {
        io.execute {
            try {
                val tmp = File(file.parentFile, "${file.name}.tmp")
                ObjectOutputStream(tmp.outputStream().buffered()).use { oos ->
                    oos.writeObject(ArrayList(snapshot))
                }
                if (file.exists()) file.delete()
                tmp.renameTo(file)
            } catch (_: Exception) {
            }
        }
    }

    companion object {
        private const val MAX_ITEMS = 150
    }
}
