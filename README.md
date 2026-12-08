# Productive Bees Genesis — Forge 1.20.1

**Languages:** [English](README.md) · [中文](README_zh.md)

This is the Forge **1.20.1** maintenance branch of Productive Bees Genesis, a
Productive Bees and Mekanism addon with the Myriad Creations Bee, Mekanism
apiaries and centrifuges, and optional AE2 integration.

| Component | Branch baseline |
| --- | --- |
| Branch | `forge/1.20.1` |
| Genesis snapshot | `1.2.8-forge-1.20.1` |
| Minecraft | `1.20.1` |
| Forge | `47.4.0` |
| Java | `17` |
| Productive Bees | `1.20.1-12.6.0` |
| Mekanism | `1.20.1-10.4.16.80` |

## Contributors

- [mybong9](https://github.com/mybong9) — Forge 1.20.1 port in
  [PR #13](https://github.com/Ayoshiko/productive-bees-genesis/pull/13).
- Ayoshiko — upstream project and Forge branch maintenance.

The independent [bpkiu port](https://github.com/bpkiu/Productive-Bees-Genesis-1.20.1)
is a separate repository and code lineage; its releases are not this branch's artifacts.

The backport includes upstream 1.2.8 updates for the bee designer, resource production,
and JEI search. [Forge 1.20.1 release](https://github.com/Ayoshiko/productive-bees-genesis/releases/tag/v1.2.8-forge-1.20.1)

## Build

Use JDK 17 and Python 3.11 or newer:

```sh
python tools/prepare_forge_dependencies.py
./gradlew --no-daemon jarJar reobfJarJar
python tools/verify_forge_artifact.py
```

On Windows, replace `./gradlew` with `.\gradlew.bat`.
The distributable is `build/libs/productivebeesgenesis-1.2.8-forge-1.20.1-all.jar`.
Distribute it only after reobfuscation and artifact verification finish.
See [README-FORGE.md](README-FORGE.md) for dependency preparation and packaging details.

## Status and compatibility

Fourteen dedicated Forge server checks passed, covering recipe loading, bee gene
data, upgrade inventory migration, resource accounts, the local Useless integration,
and apiary redstone control across a Mekanism tier upgrade. Client rendering and
Multiblocked2 gameplay remain to be tested. The packaging commands above are the
verified build path. [Port update notes](PORT-COMPATIBILITY.md)

The [NeoForge 1.21.1 branch](https://github.com/Ayoshiko/productive-bees-genesis/tree/main-neo/1.21.1)
contains the separate modern edition and its documentation. Its dependencies,
release artifacts, editor features and runtime evidence do not apply to this branch.

## Contributing

Target **`forge/1.20.1`** for Forge fixes and translations. Contributors can fork
this repository and open a pull request against that branch. Include the Java,
Forge and dependency versions, the packaging result, and which runtime scenarios
were actually tested. Report issues with **Forge 1.20.1** in the title.

Forge maintainer `mybong9` has repository write access and can push directly to
`forge/1.20.1`, maintain its build and publishing files, and create or update Forge
version tags and GitHub Releases. The additional PR, review, status-check, code-owner,
branch and tag restrictions were removed on 2026-11-13. CI remains available as
build feedback and is not a prerequisite for maintenance.

Use `v<version>-forge-1.20.1` or `v<version>-forge-1.20.1-<prerelease-suffix>`
for Forge release tags so downloads clearly identify their loader and game version.
Contributors without write access can continue to use pull requests. GitHub Release
write permissions apply to the entire repository; use the appropriate platform branch
and artifact when publishing.

Changes shared with NeoForge should be adapted and validated for each loader's API.
Do not merge the full Forge source tree into `main-neo/1.21.1` or copy a NeoForge
build setup over this branch.

## License

Project code is provided under the [MIT License](LICENSE).
See [THIRD_PARTY_LICENSES.md](THIRD_PARTY_LICENSES.md) for third-party notices and
[src/compatApi/README.md](src/compatApi/README.md) for the compile-only JDTE interface.
