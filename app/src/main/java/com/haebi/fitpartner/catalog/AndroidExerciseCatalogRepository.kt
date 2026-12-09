package com.haebi.fitpartner.catalog

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Call from IO dispatcher in the eventual screen ViewModel. No network or storage permission. */
class AndroidExerciseCatalogRepository(context: Context) {
    private val assets = context.applicationContext.assets
    fun load(): ExerciseCatalog = assets.open("exercises.v1.json").bufferedReader(Charsets.UTF_8).use {
        parseCatalog(it.readText())
    }

    companion object {
        private fun JSONObject.strictText(key: String): String =
            (get(key) as? String)?.takeIf { it.isNotBlank() } ?: throw IllegalArgumentException("Invalid " + key)
        private fun JSONObject.nullableText(key: String): String? =
            if (isNull(key)) null else strictText(key)
        private fun JSONArray.texts(): List<String> = (0 until length()).map { i ->
            (get(i) as? String)?.takeIf { it.isNotBlank() } ?: throw IllegalArgumentException("Invalid array item")
        }.also { require(it.size == it.toSet().size) { "Duplicate list item" } }
        private fun JSONObject.list(key: String) = getJSONArray(key).texts()

        internal fun parseCatalog(raw: String): ExerciseCatalog {
            val obj = JSONObject(raw)
            val version = obj.get("schemaVersion") as? Int ?: throw IllegalArgumentException("Invalid schema")
            val release = obj.get("releaseReady") as? Boolean ?: throw IllegalArgumentException("Invalid release state")
            val sources = obj.getJSONArray("sources")
            val sourceIds = (0 until sources.length()).map { sources.getJSONObject(it).strictText("id") }
            require(sourceIds.size == sourceIds.toSet().size)
            val data = obj.getJSONArray("exercises")
            val records = (0 until data.length()).map { i ->
                val e = data.getJSONObject(i)
                ExerciseRecord(
                    e.strictText("id"), e.strictText("name"), e.list("aliases"),
                    e.strictText("movement"), e.list("muscles").toSet(), e.list("equipment").toSet(),
                    Difficulty.parse(e.strictText("difficulty")), e.list("cues"), e.strictText("breathing"),
                    e.list("warnings"), e.list("restrictionTags").toSet(), e.list("substituteIds"),
                    e.list("sourceRefs").toSet(), e.strictText("reviewStatus"),
                    e.nullableText("reviewedAt"), e.nullableText("reviewer")
                )
            }
            return ExerciseCatalog(version, obj.strictText("catalogVersion"), release,
                obj.list("restrictions").toSet(), sourceIds.toSet(), records)
        }
    }
}
