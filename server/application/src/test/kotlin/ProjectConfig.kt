package anystream

import io.kotest.core.config.AbstractProjectConfig
import kotlin.time.Duration.Companion.seconds

/**
 * Hard 30s default per-test timeout. Individual tests can override via
 * `.config(timeout = ...)` when the work is genuinely slow. Without this
 * a stuck coroutine inside a test hangs the whole gradle worker.
 */
class ProjectConfig : AbstractProjectConfig() {
    override val timeout = 30.seconds
}
