package com.servpp.sdk.basic;

import com.servpp.lang.models.SppProject;
import com.servpp.sdk.CompilationException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

final class SpringProjectEmitter {
    private final Path output;
    private final String basePackage;
    private final String groupId;

    SpringProjectEmitter(Path output, String basePackage, String groupId) {
        this.output = output;
        this.basePackage = basePackage;
        this.groupId = groupId;
    }

    void emit(SppProject project, Path tests, Map<String, Object> report) throws IOException, CompilationException {
        if (project.getSppDomainMap().size() != 1)
            throw unsupported("multi-domain participant and deployment bindings");
        var domain = project.getSppDomainMap().values().iterator().next();
        var emitter = new SpringDomainEmitter(this, domain, basePackage);
        emitter.emit();
        report.put("domainCount", 1);
        report.put("scenarioCount", emitter.scenarioCount());
        report.put("target", "spring-mybatis");
        report.put("testCount", emitter.emitTests(tests));

        write("pom.xml", """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                    <modelVersion>4.0.0</modelVersion>
                    <parent>
                        <groupId>org.springframework.boot</groupId>
                        <artifactId>spring-boot-starter-parent</artifactId>
                        <version>3.5.16</version>
                        <relativePath/>
                    </parent>
                    <groupId>%s</groupId>
                    <artifactId>%s</artifactId>
                    <version>1.0-SNAPSHOT</version>
                    <properties>
                        <java.version>21</java.version>
                    </properties>
                    <dependencies>
                        <dependency>
                            <groupId>org.springframework.boot</groupId>
                            <artifactId>spring-boot-starter-web</artifactId>
                        </dependency>
                        <dependency>
                            <groupId>org.mybatis.spring.boot</groupId>
                            <artifactId>mybatis-spring-boot-starter</artifactId>
                            <version>3.0.5</version>
                        </dependency>
                        <dependency>
                            <groupId>com.h2database</groupId>
                            <artifactId>h2</artifactId>
                            <scope>runtime</scope>
                        </dependency>
                        <dependency>
                            <groupId>org.springframework.boot</groupId>
                            <artifactId>spring-boot-test</artifactId>
                            <scope>test</scope>
                        </dependency>
                        <dependency>
                            <groupId>org.springframework.boot</groupId>
                            <artifactId>spring-boot-test-autoconfigure</artifactId>
                            <scope>test</scope>
                        </dependency>
                        <dependency>
                            <groupId>org.springframework</groupId>
                            <artifactId>spring-test</artifactId>
                            <scope>test</scope>
                        </dependency>
                        <dependency>
                            <groupId>org.junit.jupiter</groupId>
                            <artifactId>junit-jupiter</artifactId>
                            <scope>test</scope>
                        </dependency>
                    </dependencies>
                    <build>
                        <plugins>
                            <plugin>
                                <groupId>org.springframework.boot</groupId>
                                <artifactId>spring-boot-maven-plugin</artifactId>
                            </plugin>
                        </plugins>
                    </build>
                </project>
                """.formatted(groupId, domain.getName()));
        javaFile(basePackage, "Application", """
                import org.springframework.boot.SpringApplication;
                import org.springframework.boot.autoconfigure.SpringBootApplication;

                @SpringBootApplication
                public class Application {
                    public static void main(String[] args) {
                        SpringApplication.run(Application.class, args);
                    }
                }
                """);
        resource("application.properties", """
                spring.datasource.generate-unique-name=true
                spring.sql.init.mode=embedded
                spring.jackson.deserialization.fail-on-unknown-properties=true
                mybatis.mapper-locations=classpath*:mappers/*.xml
                """);
        write("README.md", """
                # %s

                Open the Maven project in IntelliJ with Java 21 or later.
                Run `mvn verify` and launch it with `mvn spring-boot:run`.
                The default database is in-memory H2 and its contents expire when the application stops.

                The application runs in one process with one relational database and one JDBC
                transaction manager. Each supported transfer commits both balance movements together.
                Distributed transaction modes (AT, XA, TCC and Saga), QService and the central quantum
                store are unavailable in this project. Each balance is an ordinary relational column.

                This project is emitted by the experimental spring-mybatis compiler target.
                """.formatted(domain.getName()));
    }

    void helper(String pkg, String name) throws IOException {
        try (var template = SpringProjectEmitter.class.getResourceAsStream("/spring-mybatis/" + name + ".java")) {
            if (template == null) throw new IOException("Missing Spring target template " + name);
            javaFile(pkg, name, new String(template.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
        }
    }

    void javaFile(String pkg, String name, String body) throws IOException {
        write("src/main/java/" + pkg.replace('.', '/') + "/" + name + ".java", "package " + pkg + ";\n\n" + body);
    }

    void resource(String relative, String content) throws IOException {
        write("src/main/resources/" + relative, content);
    }

    void write(String relative, String content) throws IOException {
        Path file = output.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, java.nio.file.StandardOpenOption.CREATE_NEW);
    }

    static CompilationException unsupported(String construct) {
        return new CompilationException("SPRING_TARGET_UNSUPPORTED", "spring-mybatis does not support " + construct + ".");
    }
}
