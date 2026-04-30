package anystream

import io.kotest.core.config.AbstractProjectConfig
import kotlin.time.Duration.Companion.seconds

class ProjectConfig : AbstractProjectConfig() {
    override val timeout = 30.seconds
}
