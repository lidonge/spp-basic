# Third-party source and dependency notices

The root Apache-2.0 license covers S++'s own files in this source distribution.
It does not replace third-party terms or authorize separate closed components.

| Source input | Origin and terms |
| --- | --- |
| `examples/` | Imported public `lidonge/spp-examples` demo sources and documentation retain their scoped MIT license in `examples/LICENSE`. The book is not bundled; its reserved-rights notice remains in `examples/book/COPYRIGHT.md`. See `examples/IMPORT.json` for provenance. The SDK root Apache-2.0 license does not replace these terms. |
| `lang/src/main/resources/Java.g4` | ANTLR Java grammar, copyright 2013 Terence Parr and Sam Harwell. The full BSD notice remains in the file and in `licenses/ANTLR-Java-BSD.txt`. |
| `generator/src/main/resources/JavaSpring/methodBody.mustache` | Modified counterpart of the OpenAPI Generator 6.5.0 JavaSpring template, Apache-2.0. S++ customizes generated method dispatch. The original license and copyright notices are retained in `licenses/OpenAPI-Generator-6.5.0.txt`. See the [fixed upstream license](https://github.com/OpenAPITools/openapi-generator/blob/v6.5.0/LICENSE). |
| `generator/src/main/resources/spp.mustache` | OpenAPI sample-shaped output template, retaining its upstream-style sample metadata. This metadata is not a license grant for a user's business application. |

Maven dependencies and Node packages are resolved from the coordinates and lock
file in this tree. They are not copied into a source export. Their own licenses
apply when building or distributing JARs/VSIX files. The editor client build
copies the license texts of its bundled Node dependencies into `client-dist`.
Shaded Java distributions additionally require a complete transitive dependency
license/NOTICE inventory; retaining one colliding `META-INF/LICENSE` is insufficient.

`appframe` depends on [MyBatis 3](https://github.com/mybatis/mybatis-3) (`org.mybatis:mybatis`, Apache-2.0) for the
`mybatis` APP query provider; its optional PostgreSQL test uses `org.postgresql:postgresql` (BSD-2-Clause, test scope).
`appframe` pools JDBC connections of URL-named resources with [HikariCP](https://github.com/brettwooldridge/HikariCP)
(`com.zaxxer:HikariCP`, Apache-2.0).

The generator uses `com.servpp:mustache:1.0-SNAPSHOT` and
`com.servpp:multiexpr:1.0-SNAPSHOT`, both built from the included
[template engine source](vendor/antlrmustache/SPP-INTEGRATION.md). The maintainer
confirmed ownership and authorized both modules for Apache-2.0 distribution on
2026-10-22. Their fixed upstream revision and original file hashes are recorded
in `vendor/antlrmustache/ORIGIN.json`; local changes and original author notices
are preserved. No sibling checkout or preinstalled template JAR is required.

The Basic CLI uses Google Java Format
(`com.google.googlejavaformat:google-java-format:1.28.0`, Apache-2.0) in the
Spring/MyBatis generator worker. Emitted applications do not depend on it.
[Google Java Format source distribution](https://repo.maven.apache.org/maven2/com/google/googlejavaformat/google-java-format/1.28.0/google-java-format-1.28.0-sources.jar)

## Optional module `appframe-serial-cosid`

The optional `appframe-serial-cosid` module depends on [CosId](https://github.com/Ahoo-Wang/CosId)
(`me.ahoo.cosid:cosid-core` and `me.ahoo.cosid:cosid-store-jdbc`, version 5.1.0), Copyright 2021-present Ahoo Wang,
licensed under the Apache License 2.0. It is resolved from Maven Central and is not copied into this source tree.
Version 5.1.0 is the latest CosId release; it is built for Java 21 and later, and `appframe-serial-cosid` uses its public runtime, `SegmentGenerator`, `RangeStore` and `JdbcStore` APIs (CosId 5 is a rewrite with no 4.x API compatibility). CosId's runtime dependencies are
`org.jspecify:jspecify` (Apache-2.0) and `org.slf4j:slf4j-api` (MIT). The module is not part of `appframe`:
applications that do not use it do not receive CosId.

## Optional module `appframe-cache`

The optional `appframe-cache` module (APP key `readCache`) depends on
[Caffeine](https://github.com/ben-manes/caffeine) (`com.github.ben-manes.caffeine:caffeine`, 3.2.3, Apache License 2.0)
and on [Lettuce](https://github.com/redis/lettuce) (`io.lettuce:lettuce-core`, 6.8.1.RELEASE, Apache License 2.0) with
its runtime dependencies (Netty, Apache-2.0, and Project Reactor, Apache-2.0). Lettuce speaks to
[Valkey](https://valkey.io) (BSD 3-Clause License), which is a separate server the application operator runs; no Valkey
code is distributed here. All are resolved from Maven Central. The module is not part of `appframe`: applications that do
not use it do not receive them.

## Optional module `appframe-cache-agreed`

APP `consistency: agreed` uses `appframe-cache-agreed`, built with the `agreed` Maven profile. It uses the
separately built `com.servpp:agreecache` and `com.servpp:agreecache-valkey` artifacts, version
`0.1.0-spp-agreed-SNAPSHOT`, from the ack-executor fix on AgreeCache main.
AgreeCache is MIT licensed, copyright © 2023 lidong and © 2026 S++ project contributors.
[AgreeCache MIT license](https://github.com/lidonge/agreecache/blob/b184ca4be37b18fcbb648021a89b248f08343ac2/LICENSE)

## Native testing and source maps

The Maven class-file step uses OW2 ASM (`org.ow2.asm:asm` and `asm-tree`,
version 9.10.1) under the BSD 3-Clause License. Both are resolved from Maven
Central. The source distribution contains no ASM implementation files.
The generator JAR includes the upstream notice under
`META-INF/licenses/OW2-ASM.txt`.
[ASM 9.10.1 source distribution](https://repo.maven.apache.org/maven2/org/ow2/asm/asm/9.10.1/asm-9.10.1-sources.jar)

Petstore uses the JUnit Jupiter and Vintage engines (5.10.2) in test scope.
JUnit 5 is distributed under the Eclipse Public License 2.0.
[JUnit 5 license](https://github.com/junit-team/junit5/blob/r5.10.2/LICENSE.md)

## Other test-only dependencies

`appframe` tests generate certificates with BouncyCastle (`org.bouncycastle:bcpkix-jdk18on`, version 1.77),
Copyright The Legion of the Bouncy Castle Inc., under the Bouncy Castle License (MIT-style). It has test scope, is
resolved from Maven Central, is not copied into this tree and is not part of any produced artifact.
