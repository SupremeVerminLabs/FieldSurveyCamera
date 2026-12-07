package com.fieldsurvey.app.data

import android.content.Context
import com.fieldsurvey.core.StepOutcome
import com.fieldsurvey.core.TestSession
import com.fieldsurvey.core.TestSessionJson
import java.io.File
import java.time.Instant

/** Persists the guided-test session (core TestSessionJson) so progress survives the app being closed between steps. */
class FieldTestStore(context: Context) {
    private val file = File(context.filesDir, "test_session.json")
    private var cached: TestSession? = null

    @Synchronized
    fun session(): TestSession {
        cached?.let { return it }
        val loaded = runCatching { file.takeIf { it.exists() }?.readText() }.getOrNull()?.let { TestSessionJson.decode(it) }
        return (loaded ?: TestSession(Instant.now().toString())).also { cached = it }
    }

    @Synchronized
    fun record(o: StepOutcome): TestSession {
        val s = session().with(o.copy(atUtcIso = Instant.now().toString()))
        save(s); return s
    }

    @Synchronized
    fun reset(): TestSession { val s = TestSession(Instant.now().toString()); save(s); return s }

    private fun save(s: TestSession) {
        cached = s
        runCatching {
            val tmp = File(file.parentFile, "test_session.json.tmp")
            tmp.writeText(TestSessionJson.encode(s)); if (!tmp.renameTo(file)) { file.writeText(TestSessionJson.encode(s)); tmp.delete() }
        }
    }
}
