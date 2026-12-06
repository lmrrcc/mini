package com.cherrytest.mini.prices.adapter;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import org.jacoco.core.analysis.Analyzer;
import org.jacoco.core.analysis.CoverageBuilder;
import org.jacoco.core.analysis.ICounter;
import org.jacoco.core.analysis.ISourceFileCoverage;
import org.jacoco.core.tools.ExecFileLoader;

final class JvmCoverage {
    private JvmCoverage() {}

    static String lcov(Path execution, Path classes, Path sources) throws IOException {
        ExecFileLoader loader = new ExecFileLoader();
        loader.load(execution.toFile());
        CoverageBuilder builder = new CoverageBuilder();
        new Analyzer(loader.getExecutionDataStore(), builder).analyzeAll(classes.toFile());
        StringBuilder records = new StringBuilder();
        for (ISourceFileCoverage source : builder.getSourceFiles().stream()
                .sorted(Comparator.comparing(ISourceFileCoverage::getPackageName)
                        .thenComparing(ISourceFileCoverage::getName))
                .toList()) {
            Path path = sources.resolve(source.getPackageName()).resolve(source.getName());
            if (!Files.isRegularFile(path)) {
                throw new AdapterFailure("missing coverage source " + path);
            }
            records.append("SF:").append(path).append('\n');
            for (int line = source.getFirstLine(); line > 0 && line <= source.getLastLine(); line++) {
                int status = source.getLine(line).getStatus();
                if (status != ICounter.EMPTY) {
                    records.append("DA:").append(line).append(',').append(status == ICounter.NOT_COVERED ? 0 : 1)
                            .append('\n');
                }
            }
            records.append("end_of_record\n");
        }
        return records.toString();
    }
}
