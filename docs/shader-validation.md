# Shader troubleshooting

Simply Mirrors supports optional Iris/Oculus shaders while preserving the reflected world's geometry, entities, camera state, and clipping. Shader loaders, terrain renderers, and shader packs are client-side options; they are not bundled with the production mod.

## Checking a rendering issue

Reproduce the problem with the [default client settings](mirror-settings.md) and then with the shader pack turned off. If the issue only appears between facing mirrors, compare the same scene with `depth=0`. Include your Minecraft version, loader, shader loader and pack, camera position, and whether the problem occurs while moving. Remove personal details from logs before sharing them.
