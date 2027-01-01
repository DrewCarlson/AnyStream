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

import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;
import org.lwjgl.system.MemoryStack;

import static org.lwjgl.util.shaderc.Shaderc.*;
import static org.lwjgl.util.spvc.Spvc.*;

/** Gradle runs this source file on the build host. No GPU, driver or platform SDK is used. */
final class CompileShaders {
    private static final String PACKAGE = "// Generated from src/shaders.\npackage anystream.ui.music.visualizer\n\n";
    private static final Pattern PALETTE = Pattern.compile("uniform lowp vec3 palette\\[(\\d+)];");
    private static final Pattern VARYING = Pattern.compile("varying (\\w+ \\w+ (\\w+));");
    private static final List<String> LOCATIONS = List.of("ink", "field", "mode", "lows", "highs");

    public static void main(String[] args) throws Exception {
        var source = Path.of(args[0]);
        var output = Path.of(args[1]);
        var common = new StringBuilder(PACKAGE + "internal object ShaderPrograms {\n");
        var ios = new StringBuilder(PACKAGE + "internal fun metalSources(name: String): Pair<String, String> = when (name) {\n");
        var geometry = read(source.resolve("geometry.glsl"));
        long compiler = shaderc_compiler_initialize();
        if (compiler == 0) throw new IllegalStateException("Cannot initialize shaderc");
        try (var files = Files.list(source)) {
            for (var file : files.filter(p -> p.toString().endsWith(".vert")).sorted().toList()) {
                var name = file.getFileName().toString().replace(".vert", "");
                var vertex = read(file).replace("#include \"geometry.glsl\"", geometry);
                var custom = source.resolve(name + ".frag");
                var fragment = read(Files.exists(custom) ? custom : source.resolve("shape.frag"));
                var colors = PALETTE.matcher(vertex);
                if (!colors.find()) throw new IllegalArgumentException("Missing palette in " + file);
                var count = colors.group(1);
                var vs = metal(compiler, vertex, name, count, true);
                var fs = metal(compiler, fragment, name, count, false);
                common.append("    val ").append(name).append(" = ShaderCode(\"").append(name)
                    .append("\", ").append(literal(vertex)).append(", ").append(literal(fragment)).append(")\n");
                ios.append("    \"").append(name).append("\" -> ").append(literal(vs)).append(" to ").append(literal(fs)).append("\n");
            }
        } finally {
            shaderc_compiler_release(compiler);
        }
        Files.createDirectories(output.resolve("common"));
        Files.createDirectories(output.resolve("ios"));
        Files.writeString(output.resolve("common/ShaderPrograms.kt"), common.append("}\n"));
        Files.writeString(output.resolve("ios/MetalSources.kt"), ios.append("    else -> error(name)\n}\n"));
    }

    private static String read(Path path) throws Exception {
        return Files.readString(path).replace("\r\n", "\n");
    }

    private static String literal(String text) {
        return "\"\"\"" + text.replace("$", "${'$'}") + "\"\"\"";
    }

    // GLES uses separate uniforms. Metal receives one std140 block at buffer 0.
    // Assign explicit locations since stages can omit unused varyings.
    private static String metal(long compiler, String source, String name, String count, boolean vertex) {
        var stage = vertex ? ".vert" : ".frag";
        var body = source.replaceAll("(?m)^uniform [^;]+;", "")
            .replace("attribute vec4 item;", "layout(location=0) in vec4 item;")
            .replace("attribute vec4 seed;", "layout(location=1) in vec4 seed;")
            .replace("gl_FragColor", "pixelColor");
        body = VARYING.matcher(body).replaceAll(match ->
            "layout(location=" + LOCATIONS.indexOf(match.group(2)) + ") " + (vertex ? "out " : "in ") + match.group(1) + ";");
        var glsl = """
            #version 450
            layout(std140, binding=0) uniform Scene {
                vec2 projection;
                float pixels;
                float time;
                float extent;
                vec3 bands[64];
                vec3 palette[%s];
            };
            """.formatted(count) + (vertex ? "" : "layout(location=0) out vec4 pixelColor;\n") + body;
        long result = shaderc_compile_into_spv(compiler, glsl, vertex ? shaderc_vertex_shader : shaderc_fragment_shader,
            name + stage, "main", 0);
        if (result == 0) throw new IllegalStateException("Compilation failed for " + name + stage);
        try {
            if (shaderc_result_get_compilation_status(result) != shaderc_compilation_status_success) {
                throw new IllegalArgumentException(shaderc_result_get_error_message(result));
            }
            return translate(shaderc_result_get_bytes(result).order(ByteOrder.nativeOrder()).asIntBuffer());
        } finally {
            shaderc_result_release(result);
        }
    }

    private static String translate(IntBuffer words) {
        try (var stack = MemoryStack.stackPush()) {
            var out = stack.mallocPointer(1);
            if (spvc_context_create(out) != SPVC_SUCCESS) throw new IllegalStateException("Cannot create SPIRV-Cross context");
            long context = out.get(0);
            try {
                check(context, spvc_context_parse_spirv(context, words, words.remaining(), out));
                check(context, spvc_context_create_compiler(context, SPVC_BACKEND_MSL, out.get(0), SPVC_CAPTURE_MODE_TAKE_OWNERSHIP, out));
                long compiler = out.get(0);
                check(context, spvc_compiler_create_compiler_options(compiler, out));
                long options = out.get(0);
                check(context, spvc_compiler_options_set_uint(options, SPVC_COMPILER_OPTION_MSL_PLATFORM, SPVC_MSL_PLATFORM_IOS));
                check(context, spvc_compiler_install_compiler_options(compiler, options));
                check(context, spvc_compiler_compile(compiler, out));
                return out.getStringUTF8(0);
            } finally {
                spvc_context_destroy(context);
            }
        }
    }

    private static void check(long context, int status) {
        if (status != SPVC_SUCCESS) throw new IllegalArgumentException(spvc_context_get_last_error_string(context));
    }
}
