package com.ayoshiko.portClientSmoke;

import com.google.gson.JsonParser;
import net.minecraft.client.Minecraft;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static com.ayoshiko.portClientSmoke.PortFilterMultiplayerSmoke.check;

/** A second ForgeGradle development client with its own game directory and no account arguments. */
final class PortFilterPeer {
    static final String HOST = "FilterHost";
    static final String VIEWER = "PbgViewer";
    private static final String RESULT = "port-client-smoke-result.json";
    private Path directory;
    private Process process;

    void initialize(Minecraft client, boolean remote) throws IOException {
        Path cwd = client.gameDirectory.toPath().toRealPath();
        check(cwd.equals(Path.of("").toRealPath()) && !Files.exists(cwd.resolve(RESULT))
                && Files.isRegularFile(cwd.resolve("options.txt")), "Expected a new isolated run directory");
        check((remote ? VIEWER : HOST).equals(client.getUser().getName()), "Expected the offline development username");
        if (remote) {
            check(cwd.endsWith("filter-peer") && Files.isRegularFile(cwd.resolve("viewer.args")), "Missing peer fixture");
            directory = cwd;
        } else {
            directory = Files.createDirectory(cwd.resolve("filter-peer"));
        }
    }

    void start(int port, Map<String, Object> evidence) throws IOException {
        check(process == null && port > 0 && port <= 65535, "Invalid peer launch");
        Path bin = Path.of(required("java.home"), "bin");
        Path executable = bin.resolve(Files.isExecutable(bin.resolve("java.exe")) ? "java.exe" : "java");
        String assets = required("genesis.smoke.filterAssets");
        check(Files.isRegularFile(Path.of(assets, "indexes", "5.json")), "Missing ForgeGradle 1.20.1 assets");
        List<String> args = new ArrayList<>(List.of("-Xms256m", "-Xmx2560m", "-XX:ActiveProcessorCount=4",
                "-Djava.net.preferIPv6Addresses=system", "-Dfile.encoding=UTF-8", "-Dmixin.debug.export=true",
                "-Dgenesis.smoke.filters=true", "-Dgenesis.smoke.filterPeerPort=" + port,
                "-p", required("jdk.module.path"), "--add-modules", "ALL-MODULE-PATH",
                "--add-opens", "java.base/java.util.jar=cpw.mods.securejarhandler",
                "--add-opens", "java.base/java.lang.invoke=cpw.mods.securejarhandler",
                "--add-exports", "java.base/sun.security.util=cpw.mods.securejarhandler",
                "--add-exports", "jdk.naming.dns/com.sun.jndi.dns=java.naming"));
        for (String key : List.of("legacyClassPath.file", "ignoreList", "mergeModules", "forge.enableGameTest",
                "java.library.path", "mixin.env.remapRefMap", "mixin.env.refMapRemappingFile", "genesis.smoke.forgeVersion")) {
            if (System.getProperty(key) != null) args.add("-D" + key + "=" + System.getProperty(key));
        }
        args.addAll(List.of("-cp", required("java.class.path"), "cpw.mods.bootstraplauncher.BootstrapLauncher",
                "--launchTarget", "forgeclientuserdev", "--version", "MOD_DEV", "--assetIndex", "5",
                "--assetsDir", assets, "--gameDir", ".", "--fml.forgeVersion", required("genesis.smoke.forgeVersion"),
                "--fml.mcVersion", "1.20.1", "--fml.forgeGroup", "net.minecraftforge", "--fml.mcpVersion", "20230612.114412",
                "--username", VIEWER, "--width", "1120", "--height", "720", "--mixin.config", "productivebeesgenesis.mixins.json"));
        var options = List.of("lang:zh_cn", "guiScale:2", "onboardAccessibility:false",
                "skipMultiplayerWarning:true", "pauseOnLostFocus:false", "tutorialStep:none", "renderDistance:5",
                "simulationDistance:5", "maxFps:40", "soundCategory_master:0.0");
        Files.write(directory.resolve("options.txt"), options);
        check(Files.readAllLines(directory.resolve("options.txt")).equals(options), "Viewer options changed before launch");
        // Forge 47.4.0's early renderer can read a null earlyWindowSquir while the new fml.toml is being
        // corrected. Seed only this fixture's private copy from the already initialized development host.
        String fml = Files.readString(directory.getParent().resolve("config/fml.toml"))
                .replaceAll("(?m)^earlyWindowWidth = [0-9]+", "earlyWindowWidth = 1120")
                .replaceAll("(?m)^earlyWindowHeight = [0-9]+", "earlyWindowHeight = 720");
        check(fml.contains("earlyWindowSquir = ") && fml.contains("earlyWindowShowCPU = ")
                && fml.contains("earlyWindowLogHelpMessage = false"), "Incomplete host FML config");
        Files.writeString(Files.createDirectory(directory.resolve("config")).resolve("fml.toml"), fml);
        Files.write(directory.resolve("viewer.args"), args.stream().map(PortFilterPeer::quote).toList(),
                Charset.forName(System.getProperty("native.encoding", "UTF-8")));
        ProcessBuilder builder = new ProcessBuilder(executable.toString(), "@viewer.args").directory(directory.toFile())
                .redirectOutput(directory.resolve("stdout.log").toFile()).redirectError(directory.resolve("stderr.log").toFile());
        builder.environment().keySet().removeIf(key -> !List.of("MOD_CLASSES", "MCP_MAPPINGS", "SYSTEMROOT", "WINDIR",
                "COMSPEC", "TEMP", "TMP", "PATH", "APPDATA", "LOCALAPPDATA", "USERPROFILE", "HOME", "LANG",
                "PROGRAMDATA", "PROCESSOR_ARCHITECTURE").contains(key.toUpperCase(Locale.ROOT)));
        check(builder.environment().containsKey("MOD_CLASSES"), "Missing ForgeGradle mod class roots");
        process = builder.start();
        evidence.put("peerPid", process.pid());
        evidence.put("peerPort", port);
        Files.writeString(directory.resolve("viewer.pid"), String.valueOf(process.pid()));
    }

    private static String required(String key) {
        String value = System.getProperty(key);
        check(value != null && !value.isBlank(), "Missing development property " + key);
        return value;
    }

    private static String quote(String arg) {
        check(!arg.contains("\n") && !arg.contains("\r"), "Multiline launcher argument");
        return "\"" + arg.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    void mark(String stage) throws IOException {
        Files.createFile(directory.resolve(stage));
    }

    boolean marked(String stage) {
        return Files.isRegularFile(directory.resolve(stage));
    }

    boolean finished(Map<String, Object> evidence) throws IOException {
        if (process == null || process.isAlive()) return false;
        int code = process.exitValue();
        evidence.put("peerExitCode", code);
        Files.writeString(directory.resolve("exit.txt"), String.valueOf(code));
        check(code == 0, "Second client exited " + code + ", see filter-peer/stderr.log and stdout.log");
        var report = JsonParser.parseString(Files.readString(directory.resolve(RESULT))).getAsJsonObject();
        var peer = report.getAsJsonObject("filterMultiplayer");
        check(report.get("passed").getAsBoolean() && report.get("exitCode").getAsInt() == 0
                && VIEWER.equals(peer.get("player").getAsString()) && "complete".equals(peer.get("stage").getAsString())
                && peer.get("tcp").getAsBoolean() && peer.get("snapshots").getAsInt() >= 2,
                "Missing complete TCP peer result");
        evidence.put("peer", peer);
        return true;
    }

    void close() {
        if (process == null || !process.isAlive()) return;
        process.destroyForcibly();
        try {
            if (process.waitFor(5, TimeUnit.SECONDS)) {
                Files.writeString(directory.resolve("exit.txt"), String.valueOf(process.exitValue()));
            } else {
                System.err.println("PBG_FILTER_PEER_STILL_RUNNING " + process.pid());
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            System.err.println("PBG_FILTER_PEER_INTERRUPTED " + process.pid());
        } catch (IOException failure) {
            System.err.println("PBG_FILTER_PEER_EXIT_WRITE_FAILED " + failure);
        }
    }
}
