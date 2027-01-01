# Visualizer shaders

Author each scene once in `client/ui/src/shaders/<name>.vert`. Include
`geometry.glsl` for the shared primitives. Use `shape.frag` or add a matching
`<name>.frag`. Keep the source compatible with GLSL ES 1.00 so the OpenGL ES
renderer can use it directly and a future WebGL renderer can reuse it.

Gradle generates the Kotlin sources before UI compilation. To check just
the shaders from the repository root with JDK 21, run
`./gradlew :client:ui:generateVisualizerShaders` or
`.\gradlew.bat :client:ui:generateVisualizerShaders` on Windows.
The first build needs network access. Gradle resolves pinned LWJGL, shaderc
and SPIRV-Cross libraries for macOS, Linux and Windows on x64 and ARM64.
No separate shader compiler, GPU or graphics SDK is needed for generation.
The Android app build still uses the Android SDK. iOS builds require Xcode
on macOS.

The generator expands the shared include and emits OpenGL ES source. It
adapts the stage declarations to Vulkan GLSL, compiles to SPIR-V, then emits
Metal source for iOS. Only the build host runs the translation tools.
Generated Kotlin lives under `client/ui/build/generated/visualizers`.

Keep the declarations in sync with `CompileShaders.java` when changing
the shader interface. Vertex attributes are two float4s per vertex in
buffer 1. Metal uniforms use buffer 0 and the std140 layout in
`SceneUniforms`. Add any new stage varyings to `LOCATIONS`. Register
the mesh and generated program in `shaderScene` and keep the Canvas
fallback available during transitions and for unsupported devices.
