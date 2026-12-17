package com.fieldsurvey.core

/** Showing one map layer on its own, and putting back the layers that were on before. */
object LayerSolo {
    /** Which layers are on after showing only [id]: every other layer is switched off. */
    fun only(visible: Map<String, Boolean>, id: String): Map<String, Boolean> = visible.mapValues { (k, _) -> k == id }

    /** Puts back what was on before; a layer added since keeps its current state. */
    fun restore(current: Map<String, Boolean>, before: Map<String, Boolean>): Map<String, Boolean> = current.mapValues { (k, v) -> before[k] ?: v }
}
