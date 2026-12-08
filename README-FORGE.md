# Forge 1.20.1 port snapshot

The packaged version is `1.2.8-forge-1.20.1`. It includes upstream 1.2.8 updates
for the bee designer, resource production and JEI search. [Forge 1.20.1 release](https://github.com/Ayoshiko/productive-bees-genesis/releases/tag/v1.2.8-forge-1.20.1)

## Build

Use JDK 17 and Python 3.11 or newer. Restore the compile inputs, then build,
reobfuscate and verify the jar-in-jar artifact:

```sh
python tools/prepare_forge_dependencies.py
./gradlew --no-daemon jarJar reobfJarJar
python tools/verify_forge_artifact.py
```

On Windows use `gradlew.bat`. The output is
`build/libs/productivebeesgenesis-1.2.8-forge-1.20.1-all.jar`.
Do not distribute an artifact before `reobfJarJar` finishes.

The new optional integrations additionally require five compile-only inputs, listed
with SHA-256 hashes in `tools/forge_optional_compile_inputs.json`. Obtain the matching
AE2 LT, Ars Nouveau, PneumaticCraft, ProjectE and Useless Mod 20.2.5.6 JARs, then
stage them before building:

```sh
python tools/prepare_optional_compile_inputs.py /path/to/mods /path/to/useless-mods
```

These dependencies remain local, excluded from Git and from the Genesis JAR.
Useless integration targets the public Forge 1.20.1 recipe API in version 20.2.5.6.
The CI bootstrap prepares the pinned optional inputs alongside the base dependencies.
The release JAR was built and reobfuscated locally.

JDTE's exact 1.20.1 interface is compiled in a separate compile-only source set
and is never bundled. Java 17 and Forge 47.4.0 remain the build targets.

## Verification and scope

- Production compilation and `jarJar reobfJarJar` have passed locally with
  Forge 47.4.0, Mekanism 10.4.16.80 and Productive Bees 12.6.0.
- `gradlew.bat forgeTest --no-daemon` runs the focused Forge regression tests
  without starting Minecraft. The build workflow runs this task before packaging.
- `gradlew.bat '-Pforge_version=47.4.20' -PportSmoke runServer --no-daemon`
  runs the isolated dedicated-server port smoke with the pinned Useless Mod,
  AE2 and GuideME runtime dependencies.
- `gradlew.bat '-Pforge_version=47.4.20' -PportClientSmoke runClient --no-daemon`
  launches the isolated client probe. It checks the target mod versions, the
  Useless adapter Mixin output, first resource reload and shader registration.
  The probe uses a separate source set and is excluded from the distributable.
- Recipe/tag resource paths, NBT serialization, Forge networking, GUI APIs and
  optional integration interfaces have been backported to 1.20.1.
- The older `src/test` tree remains outside `forgeTest`; the default Gradle
  `test` suite was not part of this validation.
- Fourteen checks passed on a dedicated Forge 47.4.0 server. They cover native
  recipe loading, PB12 bee genes, centrifuge upgrades, resource accounts, the
  local Useless integration, and live apiary redstone-state preservation during
  Mekanism tier upgrade. The Issue #16 client profile on Forge 47.4.20 reached
  the title screen, completed its first resource reload and registered all three
  shaders. Visual rendering and Multiblocked2 gameplay remain to be tested.

CI checks Forge metadata, Java 17 bytecode, MixinExtras, project license notices,
and exclusion of JDTE API classes. The packaging job has a five-minute time limit.
Forge builds are published to GitHub Releases under Forge-specific version tags.

## CurseForge publishing

Publishing runs when a Forge-specific GitHub Release is published. Use a tag that
exactly matches `v<mod_version>`, such as `v1.2.8-forge-1.20.1`, and make sure its
commit is on `forge/1.20.1`. The release notes must include a `## English` section.
The workflow builds from that tag, checks the Forge 1.20.1 JAR, then uploads the
verified artifact as Forge / Minecraft 1.20.1 / Java 17.

For a controlled manual run, the workflow must first be available on the
repository's default branch. Then select the `forge/1.20.1` branch in the
`Publish Forge 1.20.1 to CurseForge` workflow and enter a published Forge release
tag whose commit contains the validator. The workflow loads that release's notes
and prerelease status before validating and uploading it. Older tags are rejected
before build or upload.

The repository Actions settings use the `CURSEFORGE_PROJECT_ID` variable and the
`CURSEFORGE_TOKEN` secret. Configure them under **Settings → Secrets and variables
→ Actions**. The project ID identifies the existing Productive Bees Genesis
CurseForge project. Keep the API token in the secret and never add it to a release
note or repository file.

See [PORT-COMPATIBILITY.md](PORT-COMPATIBILITY.md) for source references and
integration decisions. [README.md](README.md) and [README_zh.md](README_zh.md)
are the English and Chinese branch entry points. Target `forge/1.20.1` for
subsequent contributions.
