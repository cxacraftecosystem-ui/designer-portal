package com.offlinetracer.pipeline

data class StylePreset(
    val id: String,
    val name: String,
    val description: String,
    val group: String,
    val params: TraceParams,
)

object Styles {

    val ALL: List<StylePreset> = Spec.STYLES.map { spec ->
        StylePreset(
            id = spec.id,
            name = spec.name,
            description = spec.description,
            group = spec.group,
            params = TraceParams(styleId = spec.id).withLeaves(spec.overrides).sanitized(),
        )
    }

    private val index: Map<String, StylePreset> = LinkedHashMap<String, StylePreset>(ALL.size * 2).apply {
        for (s in ALL) put(s.id, s)
    }

    fun byId(id: String): StylePreset? = index[id.trim()]

    fun default(): StylePreset = index[Limits.DEFAULT_STYLE_ID] ?: ALL[0]

    fun groups(): List<String> {
        val out = ArrayList<String>(4)
        for (s in ALL) if (!out.contains(s.group)) out.add(s.group)
        return out
    }

    fun inGroup(group: String): List<StylePreset> {
        val out = ArrayList<StylePreset>(ALL.size)
        for (s in ALL) if (s.group == group) out.add(s)
        return out
    }
}
