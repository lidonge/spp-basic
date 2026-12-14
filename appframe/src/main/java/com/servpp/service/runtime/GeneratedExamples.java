package com.servpp.service.runtime;

import java.nio.file.Path;
import java.util.List;
import java.util.function.Function;
import java.util.function.Supplier;
import javax.sql.DataSource;

/** APP examples with generated request constructors and an explicit test PHY. */
public record GeneratedExamples(Supplier<DataSource> database, List<Example> entries) {
    public record Stage(String name, Supplier<Object> request) { }
    public record Restart(Stage resume, String property, Function<Path, String> url, Supplier<DataSource> database) { }
    public record Example(Stage start, Restart restart, String faultService, String timing, int times,
                          String afterService, String barrierService, int parties, String jdbcService, String point) { }
}
