package app.litereader.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class RecentItem(
    val uri: String,
    val name: String,
    val page: Int,
    val openedAt: Long,
)

/** Recently opened files and the page where the reader stopped, kept in SharedPreferences. */
class RecentsRepository(context: Context) {

    private val prefs = context.getSharedPreferences("recents", Context.MODE_PRIVATE)

    fun load(): List<RecentItem> {
        val raw = prefs.getString(KEY, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                RecentItem(
                    uri = o.getString("uri"),
                    name = o.getString("name"),
                    page = o.optInt("page", 0),
                    openedAt = o.optLong("t", 0L),
                )
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun pageFor(uri: String): Int = load().firstOrNull { it.uri == uri }?.page ?: 0

    fun touch(uri: String, name: String, page: Int) {
        val rest = load().filter { it.uri != uri }
        save(listOf(RecentItem(uri, name, page, System.currentTimeMillis())) + rest.take(MAX_ITEMS - 1))
    }

    fun updatePage(uri: String, page: Int) {
        val items = load()
        if (items.none { it.uri == uri }) return
        save(items.map { if (it.uri == uri) it.copy(page = page) else it })
    }

    fun remove(uri: String) = save(load().filter { it.uri != uri })

    private fun save(items: List<RecentItem>) {
        val arr = JSONArray()
        items.forEach {
            arr.put(
                JSONObject()
                    .put("uri", it.uri)
                    .put("name", it.name)
                    .put("page", it.page)
                    .put("t", it.openedAt)
            )
        }
        prefs.edit().putString(KEY, arr.toString()).apply()
    }

    private companion object {
        const val KEY = "items"
        const val MAX_ITEMS = 30
    }
}
