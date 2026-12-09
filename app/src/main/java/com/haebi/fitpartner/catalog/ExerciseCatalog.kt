package com.haebi.fitpartner.catalog

import java.text.Normalizer
import java.util.Locale

enum class Difficulty(val wire: String) {
    BEGINNER("beginner"), INTERMEDIATE("intermediate"), ADVANCED("advanced");
    companion object {
        fun parse(value: String): Difficulty = entries.firstOrNull { it.wire == value }
            ?: throw IllegalArgumentException("Invalid difficulty")
    }
}

data class ExerciseRecord(
    val id: String,
    val name: String,
    val aliases: List<String>,
    val movement: String,
    val muscles: Set<String>,
    val equipment: Set<String>,
    val difficulty: Difficulty,
    val cues: List<String>,
    val breathing: String,
    val warnings: List<String>,
    val restrictionTags: Set<String>,
    val substituteIds: List<String>,
    val sourceRefs: Set<String>,
    val reviewStatus: String,
    val reviewedAt: String?,
    val reviewer: String?
) {
    val reviewed: Boolean get() = reviewStatus == "approved" &&
        !reviewedAt.isNullOrBlank() && !reviewer.isNullOrBlank()
}

data class ExercisePreview(
    val id: String,
    val name: String,
    val muscles: Set<String>,
    val equipment: Set<String>,
    val difficulty: Difficulty,
    val reviewed: Boolean
)

data class ExerciseContext(
    val availableEquipment: Set<String>,
    val experience: Difficulty,
    val restrictions: Set<String>,
    val activeSymptoms: Boolean?
)

class ExerciseCatalog(
    val schemaVersion: Int,
    val catalogVersion: String,
    val releaseReady: Boolean,
    restrictions: Set<String>,
    sourceIds: Set<String>,
    records: List<ExerciseRecord>
) {
    private val knownRestrictions = restrictions.toSet()
    private val entries = records.map { record ->
        record.copy(
            aliases = record.aliases.toList(), muscles = record.muscles.toSet(),
            equipment = record.equipment.toSet(), cues = record.cues.toList(),
            warnings = record.warnings.toList(), restrictionTags = record.restrictionTags.toSet(),
            substituteIds = record.substituteIds.toList(), sourceRefs = record.sourceRefs.toSet()
        )
    }
    private val byId = entries.associateBy { it.id }
    val count: Int get() = entries.size

    init {
        require(schemaVersion == 1 && catalogVersion.isNotBlank()) { "Unsupported catalog schema" }
        require(entries.size >= 50 && entries.size == byId.size) { "Duplicate or insufficient IDs" }
        require(knownRestrictions.isNotEmpty() && sourceIds.isNotEmpty())
        for (e in entries) {
            require(e.id.matches(Regex("[a-z0-9]+(?:-[a-z0-9]+)*")) && e.name.isNotBlank() && e.movement.isNotBlank())
            require(e.muscles.isNotEmpty() && e.cues.isNotEmpty() && e.warnings.isNotEmpty() && e.breathing.isNotBlank())
            require(e.restrictionTags.isNotEmpty() && knownRestrictions.containsAll(e.restrictionTags))
            require(e.sourceRefs.isNotEmpty() && sourceIds.containsAll(e.sourceRefs))
            require(e.reviewStatus in setOf("pending", "approved"))
            require(e.reviewStatus != "approved" || e.reviewed)
            require(e.substituteIds.size == e.substituteIds.toSet().size)
            for (targetId in e.substituteIds) {
                val target = requireNotNull(byId[targetId]) { "Unknown alternative" }
                require(target.id != e.id && target.movement == e.movement && target.muscles.intersect(e.muscles).isNotEmpty())
            }
        }
        require(!releaseReady || entries.all { it.reviewed }) { "Unreviewed release" }
    }

    private fun normalize(value: String): String =
        Normalizer.normalize(value, Normalizer.Form.NFKC).lowercase(Locale.ROOT).filterNot { it.isWhitespace() }

    private fun preview(e: ExerciseRecord) = ExercisePreview(
        e.id, e.name, e.muscles.toSet(), e.equipment.toSet(), e.difficulty, releaseReady && e.reviewed
    )

    fun search(query: String = "", muscle: String? = null, equipment: String? = null, difficulty: Difficulty? = null): List<ExercisePreview> {
        val key = normalize(query)
        return entries.filter { e ->
            (key.isEmpty() || (listOf(e.id, e.name) + e.aliases).any { normalize(it).contains(key) }) &&
                (muscle == null || muscle in e.muscles) &&
                (equipment == null || equipment in e.equipment) &&
                (difficulty == null || difficulty == e.difficulty)
        }.map(::preview)
    }

    private fun eligible(e: ExerciseRecord, context: ExerciseContext): Boolean =
        releaseReady && e.reviewed && context.activeSymptoms == false &&
            knownRestrictions.containsAll(context.restrictions) &&
            e.difficulty.ordinal <= context.experience.ordinal &&
            context.availableEquipment.containsAll(e.equipment) &&
            e.restrictionTags.intersect(context.restrictions).isEmpty()

    fun eligibleForPlan(id: String, context: ExerciseContext): Boolean =
        byId[id]?.let { eligible(it, context) } ?: false

    /** Never return draft guidance or an exercise that fails restrictions/equipment. */
    fun guidance(id: String, context: ExerciseContext): ExerciseRecord? =
        byId[id]?.takeIf { eligible(it, context) }?.let { e ->
            e.copy(aliases=e.aliases.toList(), muscles=e.muscles.toSet(), equipment=e.equipment.toSet(),
                cues=e.cues.toList(), warnings=e.warnings.toList(), restrictionTags=e.restrictionTags.toSet(),
                substituteIds=e.substituteIds.toList(), sourceRefs=e.sourceRefs.toSet())
        }

    fun alternatives(id: String, context: ExerciseContext): List<ExercisePreview> =
        byId[id]?.substituteIds.orEmpty().mapNotNull { byId[it] }.filter { eligible(it, context) }.map(::preview)
}
