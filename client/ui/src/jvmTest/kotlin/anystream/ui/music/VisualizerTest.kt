/*
 * AnyStream
 * Copyright (C) 2026 AnyStream Maintainers
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */
package anystream.ui.music

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import anystream.client.PlaybackPreferences
import anystream.client.SessionDataStore
import anystream.ui.music.visualizer.Analyzer
import anystream.ui.music.visualizer.DANCE_SCENE
import anystream.ui.music.visualizer.DEFAULT_SCENE
import anystream.ui.music.visualizer.DanceFoot
import anystream.ui.music.visualizer.Detail
import anystream.ui.music.visualizer.Drift
import anystream.ui.music.visualizer.FRAMES_PER_SECOND
import anystream.ui.music.visualizer.FramePacer
import anystream.ui.music.visualizer.RecordBatch
import anystream.ui.music.visualizer.SceneFrame
import anystream.ui.music.visualizer.SceneMesh
import anystream.ui.music.visualizer.SceneRenderer
import anystream.ui.music.visualizer.SceneUniforms
import anystream.ui.music.visualizer.ShaderInputs
import anystream.ui.music.visualizer.Sound
import anystream.ui.music.visualizer.Timeline
import anystream.ui.music.visualizer.VisualPreferences
import anystream.ui.music.visualizer.palettes
import anystream.ui.music.visualizer.recordShader
import anystream.ui.music.visualizer.renderSize
import anystream.ui.music.visualizer.shaderScene
import anystream.ui.music.visualizer.silence
import anystream.ui.music.visualizer.titles
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlin.math.PI
import kotlin.math.sin

class VisualizerTest :
    FunSpec({
        // Register the graphics backend even when this suite runs alone.
        beforeSpec { ImageComposeScene(1, 1) {}.close() }

        test("every fullscreen scene has finite static geometry and matching shader inputs") {
            for (scene in titles.indices) {
                val program = checkNotNull(shaderScene(scene)) { titles[scene] }
                val inputs = ShaderInputs(program.swatches)
                program.code.vertex.contains("bands[" + inputs.audio.size / 3 + "]") shouldBe true
                program.code.vertex.contains("palette[" + inputs.inks.size / 3 + "]") shouldBe true
                for (light in listOf(false, true)) {
                    val mesh = program.mesh(Size(1920f, 1080f), light)
                    (mesh.used > 0) shouldBe true
                    (mesh.used % (2 * SceneMesh.STRIDE)) shouldBe 0
                    (0 until mesh.used).all { mesh.data[it].isFinite() } shouldBe true
                }
            }
        }

        test("dance joints fit the shader buffer and respond independently to each band") {
            val scene = checkNotNull(shaderScene(DANCE_SCENE))
            val inputs = ShaderInputs(scene.swatches)
            val mesh = scene.mesh(Size(600f, 600f), false)
            for (i in 0 until mesh.used step SceneMesh.STRIDE) {
                for (joint in i..i + 1) {
                    (mesh.data[joint].toInt() in 0 until inputs.audio.size / 6) shouldBe true
                }
                (mesh.data[i + 2] in 0f..1f) shouldBe true
                (mesh.data[i + 3].toInt() in scene.swatches.indices) shouldBe true
            }

            fun pose(sound: Sound): List<Float> {
                inputs.update(SceneFrame(DANCE_SCENE, 0, 1f, null, Array(85) { sound }, false))
                return inputs.audio.toList()
            }
            val poses = listOf(silence, Sound(1f, 0f, 0f), Sound(0f, 1f, 0f), Sound(0f, 0f, 1f)).map(::pose)
            poses.distinct().size shouldBe 4
            pose(silence) shouldBe poses.first()
        }

        test("silk stays in a single preview strip and keeps moving between beats") {
            val scene = checkNotNull(shaderScene(DANCE_SCENE))
            for (size in listOf(Size(600f, 600f), Size(1920f, 1080f))) {
                val full = scene.mesh(size, false).used / SceneMesh.STRIDE
                val light = scene.mesh(size, true).used / SceneMesh.STRIDE
                (full <= Short.MAX_VALUE && light < full) shouldBe true
            }
            val pacer = FramePacer()
            val timeline = Timeline()

            fun tick(i: Int): Boolean {
                timeline.advance(1f / 60, 0, dancing = true)
                return pacer.ready(i * 16_666_667L, 1f / 60, silence, reduced = false, continuousMotion = true)
            }
            for (i in 1..240) tick(i)
            (241..300).count(::tick) shouldBe 30
            (timeline.frame(DANCE_SCENE, 0, false).phase > 1.5f) shouldBe true
        }

        test("strong bass attacks tilt the hips then rebound without shaking on sustained notes") {
            val inputs = ShaderInputs(checkNotNull(shaderScene(DANCE_SCENE)).swatches)

            fun hipTilt(
                low: Float,
                start: Int,
                end: Int,
            ): Float {
                val history = Array(85) { if (it in start..end) Sound(low, 0f, 0f) else silence }
                inputs.update(SceneFrame(DANCE_SCENE, 0, .6f, null, history, false))
                return inputs.audio[9] // sine of the hip rotation in joint 1
            }
            val sway = hipTilt(0f, 0, 84)
            hipTilt(1f, 0, 84) shouldBe sway
            hipTilt(.25f, 0, 2) shouldBe sway
            (hipTilt(1f, 0, 2) < sway - .1f) shouldBe true
            (hipTilt(1f, 4, 7) > sway + .05f) shouldBe true
        }

        test("the dancer transfers weight without lifting both heels or sliding her toes") {
            val scene = checkNotNull(shaderScene(DANCE_SCENE))
            val inputs = ShaderInputs(scene.swatches)
            val history = Array(85) { Sound(.6f, .5f, .3f) }
            // Toe pads now live directly in stage space. Check that the
            // moving arch and stationary pad share the same contact point.
            val mesh = scene.mesh(Size(600f, 600f), false)
            for (foot in DanceFoot.entries) {
                val data = mesh.data
                val vertices = 0 until mesh.used step SceneMesh.STRIDE
                vertices.any { i ->
                    data[i] == foot.joint.toFloat() && data[i + 1] == 0f && data[i + 2] == 1f &&
                        data[i + 6] == foot.toe.toFloat() && data[i + 7] == 254f
                } shouldBe true
                vertices.any { i ->
                    data[i] == 0f && data[i + 4] == foot.toe.toFloat() && data[i + 5] == 254f
                } shouldBe true
            }
            val lifted = mutableSetOf<DanceFoot>()
            repeat(180) { step ->
                inputs.update(SceneFrame(DANCE_SCENE, 0, step / 30f, null, history, false))
                var planted = 0
                for (foot in DanceFoot.entries) {
                    // The origin of each foot transform is the ball of the foot.
                    val i = foot.joint * 6
                    inputs.audio[i + 2] shouldBe foot.toe.toFloat()
                    inputs.audio[i + 5] shouldBe 254f
                    val pitchSin = inputs.audio[i + 3]
                    if (pitchSin == 0f) planted++
                    if (pitchSin > .5f) lifted.add(foot)
                }
                (planted >= 1) shouldBe true
            }
            lifted shouldBe DanceFoot.entries.toSet()
        }

        test("record geometry uses complete static strips at both detail levels") {
            for (size in listOf(Size(1920f, 1080f), Size(960f, 540f), Size(2560f, 1080f))) {
                val full = RecordBatch(size, false)
                val light = RecordBatch(size, true)
                (full.used > light.used) shouldBe true
                for (batch in listOf(full, light)) {
                    (batch.used % (2 * SceneMesh.STRIDE)) shouldBe 0
                    (0 until batch.used).all { batch.data[it].isFinite() } shouldBe true
                    val kinds = (0 until batch.used step SceneMesh.STRIDE).map { batch.data[it].toInt() }
                    kinds.toSet() shouldBe (0..8).toSet()
                }
            }
        }

        test("train layers have complete strips at both detail levels") {
            val shader = checkNotNull(shaderScene(8))
            for (light in listOf(false, true)) {
                val mesh = shader.mesh(Size(1920f, 1080f), light)
                (mesh.used % (2 * SceneMesh.STRIDE)) shouldBe 0
                val kinds = (0 until mesh.used step SceneMesh.STRIDE).map { mesh.data[it].toInt() }
                kinds.toSet() shouldBe (0..9).toSet()
            }
        }

        test("shader uniforms follow the same delayed audio and colors as Canvas") {
            val inputs = ShaderInputs(recordShader.swatches)
            val history = Array(85) { silence }
            history[0] = Sound(1f, 0f, 0f)
            history[2] = Sound(0f, 1f, 0f)
            history[63] = Sound(0f, 0f, 1f)
            inputs.update(SceneFrame(DEFAULT_SCENE, 0, 1f, null, history, false))
            inputs.audio[0] shouldBe .45f
            inputs.audio[1] shouldBe .17f
            inputs.audio.last() shouldBe .888f
            val original = inputs.inks.copyOf()
            inputs.update(SceneFrame(DEFAULT_SCENE, 1, 2f, null, Array(85) { silence }, false))
            inputs.audio.all { it == 0f } shouldBe true
            original.contentEquals(inputs.inks) shouldBe false
        }

        test("Metal uniforms align history and palette vectors on 16-byte boundaries") {
            val inputs = ShaderInputs(recordShader.swatches)
            val history = Array(85) { Sound(1f, .5f, .25f) }
            inputs.update(SceneFrame(DEFAULT_SCENE, 0, 2f, null, history, false))
            val uniforms = SceneUniforms(inputs)
            uniforms.update(inputs, Size(1200f, 600f), 123f, 2f)
            val data = uniforms.data
            data.take(8) shouldBe listOf(1f / 600f, -1f / 300f, 1f, 2f, 123f, 0f, 0f, 0f)
            data.size shouldBe 264 + inputs.inks.size / 3 * 4
            (data.size * 4 <= 4096) shouldBe true
            val packed = inputs.audio + inputs.inks
            packed.indices.forEach { i ->
                data[8 + i / 3 * 4 + i % 3] shouldBe packed[i]
            }
        }

        test("fullscreen remote controls reserve alternate refreshes without switching detail") {
            val pacer = FramePacer()
            val sound = Sound(.45f, .31f, .28f)

            fun tick(i: Int) = pacer.ready(i * 16_666_667L, 1f / 60, sound, reduced = false, controlsVisible = i <= 60)
            (1..60).count(::tick) shouldBe 30
            (61..120).count(::tick) shouldBe 60
        }

        test("the television buffer preserves aspect ratio and never upscales a small display") {
            renderSize(IntSize(1920, 1080), 720) shouldBe IntSize(1280, 720)
            renderSize(IntSize(3840, 2160), 540) shouldBe IntSize(960, 540)
            renderSize(IntSize(1280, 720), 1080) shouldBe IntSize(1280, 720)
        }

        test("frame pacing limits work without sleeping through a new beat") {
            val sound = Sound(.45f, .31f, .28f)
            for (reduced in listOf(false, true)) {
                val timer = FramePacer()
                var time = 0L

                fun tick(level: Sound): Boolean {
                    time += 8_333_333L
                    return timer.ready(time, 1f / 120, level, reduced)
                }
                (1..120).count { tick(sound) } shouldBe if (reduced) 30 else 60
                repeat(420) { tick(silence) }
                (1..120).count { tick(silence) } shouldBe 6
                tick(sound) shouldBe true
            }
        }

        test("decoded tones drive the corresponding band and fade smoothly to silence") {
            for (rate in listOf(44100, 48000)) {
                val window = rate / FRAMES_PER_SECOND
                for ((index, hz) in listOf(60, 750, 8000).withIndex()) {
                    val analyzer = Analyzer(rate)
                    val values = mutableListOf<Float>()
                    repeat(48 * window) { i ->
                        val sample = if (i < 18 * window) .16f * sin(2 * PI * hz * i / rate).toFloat() else 0f
                        val sound = analyzer.push(sample) ?: return@repeat
                        val bands = listOf(sound.low, sound.mid, sound.high)
                        if (values.size == 15) {
                            (bands[index] > .4f) shouldBe true
                            (bands.filterIndexed { k, _ -> k != index }.max() < .09f) shouldBe true
                        }
                        values.add(bands[index])
                    }
                    values.size shouldBe 48
                    (values.first() > .1f && values[19] > .3f && values.last() < .04f) shouldBe true
                    values.drop(19).zipWithNext().all { (a, b) -> a >= b && a - b < .2f } shouldBe true
                }
            }
        }

        test("all scenes draw at cover and television sizes with both detail budgets and drifting colors") {
            val renderer = SceneRenderer()
            val drift = Drift()
            val scope = CanvasDrawScope()
            for (width in listOf(270, 480)) {
                val canvas = Canvas(ImageBitmap(width, 270))
                for (index in titles.indices) {
                    for (light in listOf(true, false)) {
                        renderer.reduced = light
                        scope.draw(Density(1f), LayoutDirection.Ltr, canvas, Size(width.toFloat(), 270f)) {
                            drift.advance(2f)
                            renderer.draw(this, index, 14.32f, palettes.lastIndex, drift.blend) { delay ->
                                (delay in 0..84) shouldBe true
                                Sound(.74f, .31f, .25f)
                            }
                        }
                    }
                }
            }
        }

        test("auto detail ignores an isolated stall and reduces only the persistently slow scene") {
            val detail = Detail(Detail.Mode.Auto)
            detail.reduced(0, .016f) shouldBe false
            detail.reduced(0, .2f) shouldBe false
            repeat(90) { detail.reduced(0, .016f) shouldBe false }
            repeat(8) { detail.reduced(0, .11f) }
            detail.reduced(0, .016f) shouldBe true
            detail.reduced(1, .016f) shouldBe false
        }

        test("the player remembers per-scene colors and device preferences") {
            val data = object : SessionDataStore {
                private val values = mutableMapOf<String, String>()

                override fun read(key: String) = values[key]

                override fun write(
                    key: String,
                    value: String,
                ) {
                    values[key] = value
                }

                override fun remove(key: String) {
                    values.remove(key)
                }
            }
            val preferences = PlaybackPreferences(data)
            val options = VisualPreferences(preferences)
            options.scene shouldBe DEFAULT_SCENE
            options.keepsScreenOn shouldBe true
            options.selectPalette(palettes.lastIndex)
            options.selectScene(1)
            options.selectPalette(2)
            options.selectDetail(Detail.Mode.Light.ordinal)
            options.keepScreenOn(false)
            val restored = VisualPreferences(PlaybackPreferences(data))
            restored.keepsScreenOn shouldBe false
            restored.scene shouldBe 1
            restored.detail shouldBe Detail.Mode.Light
            restored.palette shouldBe 2
            restored.selectScene(DEFAULT_SCENE)
            restored.palette shouldBe palettes.lastIndex
        }
    })
