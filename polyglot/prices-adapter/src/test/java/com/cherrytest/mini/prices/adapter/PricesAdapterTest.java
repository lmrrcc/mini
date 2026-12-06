package com.cherrytest.mini.prices.adapter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PricesAdapterTest {
    @Test
    void describes_the_mini_prices_protocol_like_the_python_adapter() {
        assertThat(Http.JSON.writeValueAsString(PricesAdapter.describe())).isEqualTo(
                "{\"protocol\":1,\"name\":\"mini-prices\",\"phases\":[\"integration\",\"functional\",\"visual\"],"
                        + "\"execution\":[\"local\",\"container\"]}");
    }

    @Test
    void maps_backend_options_to_packages_and_images() {
        assertThat(Backend.of("java-gradle").packageName()).isEqualTo("mini-java-gradle-mcap");
        assertThat(Backend.of("rust").image()).isEqualTo("cherry-test-rust:1.96.0");
        assertThat(Backend.of("java").jvm()).isTrue();
        assertThat(Backend.of("cpp").jvm()).isFalse();
        assertThatThrownBy(() -> Backend.of("kotlin-ktor")).hasMessage("unknown sample backend");
    }

    @Test
    void quotes_commands_like_python_reprs_in_failure_messages() {
        assertThat(Commands.repr(List.of("docker", "compose", "it's")))
                .isEqualTo("'['docker', 'compose', \"it's\"]'");
    }

    @Test
    void compares_json_bodies_by_value_and_text_bodies_exactly() {
        assertThat(Http.Body.json("{\"status\": \"ok\"}")).isEqualTo(Http.Body.json("{\"status\":\"ok\"}"));
        assertThat(new Http.Body.Text("a")).isNotEqualTo(new Http.Body.Text("a "));
    }

    @Test
    void reads_playwright_specs_and_imports_attachments_from_outside_the_output(@TempDir Path root) throws IOException {
        Path output = Files.createDirectories(root.resolve("output"));
        Path screenshot = root.resolve("polyglot/browser/actual.png");
        Files.createDirectories(screenshot.getParent());
        Files.write(screenshot, new byte[] {1, 2, 3});
        String report = """
                {"suites":[{"specs":[],"suites":[{"specs":[
                  {"title":"react value screenshot","tests":[{"status":"expected","results":[{"status":"passed","duration":12,
                    "attachments":[{"name":"actual screenshot","path":"%s","contentType":"image/png"}],"errors":[]}]}]},
                  {"title":"vue value screenshot","tests":[{"status":"unexpected","results":[{"status":"failed","duration":5,
                    "attachments":[],"errors":[{"message":"pixels differ"}]}]}]}
                ]}]}],"errors":[{"message":"worker crashed"}]}
                """.formatted(screenshot);
        BrowserReport.Parsed parsed = BrowserReport.parse(Http.JSON.readTree(report), root, output, 0);
        assertThat(parsed.tests()).extracting(TestRecord::name, TestRecord::passed, TestRecord::durationMs)
                .containsExactly(
                        tuple("react value screenshot", true, 12L),
                        tuple("vue value screenshot", false, 5L));
        assertThat(parsed.tests().get(1).message()).isEqualTo("pixels differ");
        Path imported = Path.of(parsed.tests().getFirst().attachments().getFirst().path());
        assertThat(imported).startsWith(output.resolve("browser-artifacts/imported").toRealPath().getParent());
        assertThat(Files.readAllBytes(imported)).containsExactly(1, 2, 3);
        assertThat(parsed.errors()).containsExactly("worker crashed");
        assertThat(Files.readString(screenshot.resolveSibling("actual.png"), StandardCharsets.ISO_8859_1)).hasSize(3);
    }
}
