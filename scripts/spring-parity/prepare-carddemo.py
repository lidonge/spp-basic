#!/usr/bin/env python3
"""Share the generated CardDemo test context and reset its PostgreSQL tables per case."""
import argparse
import re
from pathlib import Path


def prepare(tests: Path) -> None:
    fixtures = sorted(tests.glob("*TestFixture.java"))
    cases = sorted(tests.glob("*Test.java"))
    if not fixtures or not cases:
        raise ValueError(f"Expected generated CardDemo tests in {tests}")

    endpoint_pattern = re.compile(
        r'^    @PostMapping\("([^"]+)"\)\n'
        r'    Map<String, Object> [\s\S]+?^    }\n', re.MULTILINE
    )
    endpoints = {}
    package = None
    for path in fixtures:
        source = path.read_text()
        package = source.splitlines()[0]
        for route in endpoint_pattern.finditer(source):
            method = route.group(0)
            if endpoints.setdefault(route.group(1), method) != method:
                raise ValueError(f"Different generated methods for route {route.group(1)}")
        field = "  @Autowired JdbcTemplate db;\n"
        if field not in source:
            raise ValueError(f"No generated JDBC fixture in {path}")
        source = source.replace(field, field + '''
    @org.junit.jupiter.api.BeforeEach
    void resetPostgresFixture() {
        String tables = db.queryForObject(
                "SELECT string_agg(format('%I.%I', schemaname, tablename), ',') "
                + "FROM pg_tables WHERE schemaname = current_schema()", String.class);
        if (tables != null) db.execute("TRUNCATE TABLE " + tables + " RESTART IDENTITY CASCADE");
    }
''', 1)
        path.write_text(source)
    if not endpoints:
        raise ValueError("No generated test-only endpoint bodies were collected")

    (tests / "CardDemoPostgresTestBeans.java").write_text(package + '''

import java.util.Map;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

@org.springframework.boot.test.context.TestConfiguration
class CardDemoPostgresTestBeans {
    @org.springframework.boot.test.context.TestComponent
    @org.springframework.web.bind.annotation.RestController
    static class TestScenarioEndpoint {
        private final org.springframework.context.ApplicationContext context;

        TestScenarioEndpoint(org.springframework.context.ApplicationContext context) {
            this.context = context;
        }

''' + "\n".join(endpoints.values()) + "    }\n}\n")

    for path in cases:
        source = path.read_text()
        source = re.sub(
            r'(classes = \{[^,}]+)(?:, [\w.]+\.TestBeans\.class)?(\},)',
            r'\1, CardDemoPostgresTestBeans.class\2',
            source, count=1,
        )
        if ", CardDemoPostgresTestBeans.class}" not in source:
            raise ValueError(f"No generated Spring Boot test configuration in {path}")
        source = source.replace("@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)\n", "")
        path.write_text(source)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("tests", type=Path)
    prepare(parser.parse_args().tests)
