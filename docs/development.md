# Building and testing Simply Mirrors

## Target matrix

See [the mod overview](../README.md) for installation and usage. The build matrix comes from [targets.json](../tools/targets.json).

| Minecraft | Fabric | Forge / NeoForge | Java |
|---|---|---|---|
| 1.16.5 | Fabric | Forge 36.2.42 | 8 |
| 1.20.1 | Fabric | Forge 47.4.0 | 17 |
| 1.21.1 | Fabric | NeoForge 21.1.228 | 21 |
| 26.1.2 | Fabric | NeoForge 26.1.2.76 | 25 |

Minecraft 26.1.2 requires the OpenGL renderer.

Each row produces two separate jars; install only the artifact matching your Minecraft version and loader. Forge is used for the older versions, NeoForge for the newer versions. Fabric builds require Fabric API. Forge and NeoForge builds need only their matching loader; Architectury API and Immersive Portals are not runtime dependencies.

## Build

Install Python 3.11+ and JDK 21 for the legacy build and JDK 25 for the 26.1.2 builds. Gradle toolchains resolve the compilation JDKs (8, 17, 21, 25). Set `JAVA_HOME` to JDK 21 for legacy commands or JDK 25 when building Minecraft 26.1.2. No machine-specific paths are checked in.

```sh
python tools/build.py                       # shared tests + all eight production jars
python tools/build.py --target forge-1.16.5 # tests + one target
```

On Windows, use `gradlew.bat` instead of `./gradlew` for direct Gradle commands:

```sh
./gradlew -Ptarget=common :common:test
./gradlew -Ptarget=fabric-1.20.1 :fabric-1.20.1:build
cd fabric-26.1.2
./gradlew build
```

The root wrapper is Gradle 8.14. Forge 1.16.5 uses its own Gradle 8.14 build with ForgeGradle 6.0.54 and MixinGradle 0.7.38, avoiding Loom's incomplete remapping of Forge's legacy coremods. Each 26.1.2 module has an independent Gradle 9.2.1 wrapper because the Minecraft 26 toolchain differs from the older Loom builds. `tools/build.py` selects the correct build root and verifies each production jar's metadata, entrypoint, included shared classes, and Java bytecode level.

## Development client

The Forge 1.20.1 development client includes JEI 15.20.0.106 for browsing mirror items and recipes. JEI is a development-only dependency and is not bundled with Simply Mirrors or published as a required dependency.

```sh
./gradlew -Ptarget=forge-1.20.1 :forge-1.20.1:runClient
```

Install the pinned shader development stack and enable Complementary:

```sh
python tools/shader_stack.py --target forge-1.20.1 --client forge-1.20.1/run
```

The installer requires Python 3.11 or newer and verifies SHA-512 downloads. Installed development clients load their matching stack automatically; use `-PmirrorsShaderStack=off` for a vanilla baseline. Server runs exclude these client mods. Production jars do not bundle shader dependencies.

| Target | Shader loader | Terrain renderer |
| --- | --- | --- |
| Fabric 1.16.5 | Iris 1.4.5 | Sodium 0.2.0 |
| Forge 1.16.5 | Oculus 1.4.8 | Rubidium 0.2.13 |
| Fabric 1.20.1 | Iris 1.7.6 | Sodium 0.5.12 beta 2 |
| Forge 1.20.1 | Oculus 1.8.0 | Embeddium 0.3.31 |
| Fabric 1.21.1 | Iris 1.8.8 | Sodium 0.6.13 |
| NeoForge 1.21.1 | Iris 1.8.12 | Sodium 0.6.13 |
| Fabric / NeoForge 26.1.2 | Iris 1.11.4 | Sodium 0.9.2 |

All targets use Complementary Reimagined r5.9.3. Exact artifacts and upstream URLs are recorded in [the shader lock](../tools/shader/stack-lock.json).

## Layout

- `common`: loader- and Minecraft-independent Java 8 sources and reflection-math regression tests.
- `common-<version>`: version-specific blocks, reflection renderers, and compatibility mixins shared by both loaders.
- `fabric-<version>`, `forge-<version>`, `neoforge-<version>`: platform bootstraps, exact-version metadata, and development launch configurations.
- `tools/targets.json`: complete eight-target packaging matrix.
- `.github/workflows/build.yml`: shared tests and separate artifact builds for every target when called or dispatched manually.

## Validation

Jenkins orchestration and GitHub/CurseForge publication are centralized in [NsTut-CICD](https://github.com/UpperMoon0/NsTut-CICD). Publishing requires an explicitly reviewed exact-build request after the complete eight-target acceptance suite succeeds; see [releasing](releasing.md). The source checkout only collects verified artifacts and source provenance.

Shared tests cover reflection vector/matrix parity, inverse transforms, glass projection alignment, oblique wall clipping, and coplanar grouping. Every production artifact is checked for version/loader identity, Java level, block/item resources, mixin metadata, and license notices. The isolated visual workflow launches a disposable dedicated server and client, places an asymmetric red/green/blue fixture behind the player and an opaque wall behind the mirrors, then checks the captured reflection's colors, handedness, completed render passes, creative tab, and OpenGL error state. Artifacts include the capture and logs for each target. The fixture is rebuilt in all six orientations, checking side walls, floors, and ceilings independently of the saved placement direction. Each orientation also exercises angled views and must complete at least 120 reflection frames before capture.

To run one target locally, install Pillow and use `python tools/visual_smoke.py --target fabric-1.20.1`. Linux CI supplies Xvfb and Mesa software rendering. The script refuses to reuse an existing test world. Test probes are compiled into a separate build directory and are rejected by the production packaging check.

Add `--shaders` for the same six-face checks with the locked shader pack active, or `--run-name <new-name>` for a fresh isolated retry. Shader captures require Iris/Oculus' public API to report an active pack. The shader workflow collects screenshots, per-face results and logs. It requires an active shader pack and actual reflected markers in all six orientations. The fixture holds time at noon and disables weather changes; shader color checks account for lighting while rejecting flat textures, missing markers, and incorrect handedness. See [shader validation findings](shader-validation.md).

## Checking facing mirrors

Run `python tools/visual_smoke.py --target forge-1.20.1 --combined-visual --recursive --run-name facing-glass` in an isolated checkout. Use a fresh run name each time. The north view must show a yellow marker inside the opposite mirror and record nested draws. The five remaining orientations use the ordinary fixture. This checks image correctness and does not measure performance.

## Rendering implementation

The [client settings](mirror-settings.md) apply locally. One direct view covers all visible tiles on the same plane. The renderer draws nested views in depth-first order, then composites each child against its parent's depth. Each active depth owns a separate full-size render target. The renderer releases these targets on resolution changes, settings changes and world exit. A mirror that reaches a recursion limit shows its block texture inside the last reflection.

Each exposed cube face defines its own reflection plane; the legacy placement-facing property is retained only for compatibility with existing blocks. The camera position and view are reflected using the standalone planar-reflection vector and matrix helpers. A version adapter renders the same world to an offscreen target, then projects that texture onto the full mirror face with world depth testing. Vanilla rendering uses an oblique near plane at the glass. Minecraft 1.20.1 and 1.21.1 use bounded reflection-only camera-cube fitting; if a copied terrain frustum cannot fit the camera cube, it conservatively retains loaded sections rather than hanging the render thread. Normal-camera culling is unchanged. Active Iris/Oculus packs retain ordinary perspective for depth reconstruction and receive a separate mirror clip plane in their final vertex-producing world shaders. Fullscreen and shadow passes suspend that clipping state. Shader framebuffer depth attachments and depth-write masks are restored when switching cameras; modern Sodium also receives the reflected projection and synchronous visibility lists. This excludes blocks behind the mirror and prevents the wall from obscuring the reflected room. Render targets and projection resources are released on world unload and shutdown.
