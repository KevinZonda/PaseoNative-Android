import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

// Use exactly the same Java properties encoding and relative paths as app/build.gradle.kts.
// Passwords are passed only in the child process environment, never as command arguments.
class SignApk {
    public static void main(String[] args) throws Exception {
        if (args.length != 4) throw new IllegalArgumentException("Expected config, apksigner jar, input and output");
        Path config = Path.of(args[0]).toAbsolutePath();
        Properties props = new Properties();
        try (var stream = Files.newInputStream(config)) {
            props.load(stream);
        }
        Path key = config.resolveSibling(props.getProperty("storeFile"));
        var sign = new ProcessBuilder(
            Path.of(System.getProperty("java.home"), "bin", "java").toString(),
            "-jar", args[1], "sign", "--ks", key.toString(), "--ks-key-alias", props.getProperty("keyAlias"),
            "--ks-pass", "env:PN_STORE_PASS", "--key-pass", "env:PN_KEY_PASS",
            "--v4-signing-enabled", "false", "--out", args[3], args[2]
        );
        sign.environment().put("PN_STORE_PASS", props.getProperty("storePassword"));
        sign.environment().put("PN_KEY_PASS", props.getProperty("keyPassword"));
        System.exit(sign.inheritIO().start().waitFor());
    }
}
