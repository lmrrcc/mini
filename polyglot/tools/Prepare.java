import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

public final class Prepare {
    private record Image(String name, String tag) {}

    private static final List<Image> IMAGES = List.of(
            new Image("native", "cherry-test-native:bookworm"),
            new Image("rust", "cherry-test-rust:1.96.0"),
            new Image("browser", "cherry-test-browser:1.64.0"));

    private Prepare() {}

    public static void main(String[] arguments) throws IOException, InterruptedException {
        boolean browserOnly = List.of(arguments).contains("--browser-only");
        Path root = Path.of(System.getProperty("jdk.launcher.sourcefile", "polyglot/tools/Prepare.java"))
                .toAbsolutePath()
                .getParent()
                .getParent()
                .getParent();
        for (Image image : IMAGES) {
            if (browserOnly && !image.name().equals("browser")) {
                continue;
            }
            Process process = new ProcessBuilder("docker", "build", "-f",
                            root.resolve("polyglot/tools").resolve(image.name() + ".Dockerfile").toString(),
                            "-t", image.tag(), root.toString())
                    .inheritIO()
                    .start();
            int status = process.waitFor();
            if (status != 0) {
                System.err.println("docker build of " + image.tag() + " exited " + status);
                System.exit(status);
            }
        }
    }
}
