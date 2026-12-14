#!/usr/bin/env python3
"""Stage the native Java test bodies and Spring-only fixtures in an emitted project."""
import re
import shutil
import sys
from pathlib import Path

scripts = Path(__file__).resolve().parent
repo = scripts.parent.parent
project = Path(sys.argv[1])
properties = project / 'src/main/resources/application.properties'
properties.write_text(properties.read_text().replace('spp.web.envelope-enabled=false',
                                                    'spp.web.envelope-enabled=true'))
native = repo / 'examples/demos/petstore/src/test'
package = 'com/servpp/petdemo'
destination = project / 'src/test/java' / package
destination.mkdir(parents=True, exist_ok=True)
resources = project / 'src/test/resources'
resources.mkdir(exist_ok=True)
shutil.copy2(native / 'resources/participant-names.json', resources)
shutil.copy2(scripts / 'PetstoreSpring.java', destination)
shutil.copy2(scripts / 'SpringFaults.java', destination)

pom = project / 'pom.xml'
body = pom.read_text()
if '<groupId>junit</groupId>' not in body:
    pom.write_text(body.replace('    </dependencies>', '''        <dependency>
            <groupId>junit</groupId>
            <artifactId>junit</artifactId>
            <version>4.13.2</version>
            <scope>test</scope>
            <exclusions>
                <exclusion><groupId>org.hamcrest</groupId><artifactId>hamcrest-core</artifactId></exclusion>
            </exclusions>
        </dependency>
    </dependencies>''', 1))

for name in ('PetstoreCatalogueTest', 'PetstoreTechnicalServicesTest', 'PetstoreScenarioTest', 'PetstoreRestartProbe'):
    text = (native / 'java' / package / f'{name}.java').read_text()
    text = re.sub(r'^import org\.junit\.(Test|Before|After|\*);\n', '', text, flags=re.M)
    text = text.replace('import static org.junit.Assert.*;', 'import org.junit.jupiter.api.*;\nimport static org.junit.Assert.*;')
    text = text.replace('@Before ', '@BeforeEach ').replace('@After ', '@AfterEach ')
    text = text.replace('@Test(timeout = 60000)', '@Test @Timeout(60)')
    text = text.replace('import com.servpp.service.runtime.ExampleJdbcFaults;\n', '')
    text = text.replace('import com.servpp.service.runtime.ExampleServiceFaults;\n', '')
    text = text.replace('import com.servpp.service.transaction.TransactionOutcomes;\n', '')
    text = text.replace('import com.servpp.service.idempotency.BusinessIdempotencyManager;\n', '')
    text = text.replace('com.servpp.service.idempotency.BusinessIdempotencyManager.', 'PetstoreSpring.')
    text = text.replace('BusinessIdempotencyManager.', 'PetstoreSpring.')
    text = text.replace('com.servpp.service.runtime.InvocationContext.', 'PetstoreSpring.')
    text = text.replace('ExampleServiceFaults.activate', 'SpringFaults.activate').replace('ExampleJdbcFaults.activate', 'SpringFaults.activate')
    text = text.replace('TransactionOutcomes.', 'SpringFaults.')
    text = text.replace('shop.ledgerConnection()', 'shop.connection()')
    text = text.replace('DriverManager.getConnection(shop.jdbcUrl)', 'shop.connection()')
    text = text.replace('statement.execute("SHUTDOWN")', 'if (shop.jdbcUrl.startsWith("jdbc:h2:")) statement.execute("SHUTDOWN")')
    text = text.replace('select cartLineId from SHOP_CART_LINES', r'select \"CARTLINEID\" from \"SHOP_CART_LINES\"')
    text = text.replace('from SHOP_CART_LINE_PLAYERS', r'from \"SHOP_CART_LINE_PLAYERS\"')
    text = text.replace('from petstore_quantum_value', 'from TEST_QUANTUM_VALUE')
    text = text.replace('from petstore_quantum_journal', 'from TEST_QUANTUM_JOURNAL')
    text = text.replace('select revision_token from petstore_records where object_type=? and object_id=?',
                        r'''select \"SPP_REVISION\" from \"SHOP_BUYERS\" where ? = 'Buyer' and \"MEMBERSHIPNUMBER\"=?''')
    if name == 'PetstoreScenarioTest':
        start = text.index('        try (var connection = shop.connection();',
                           text.index('public void quantumPaymentDoesNotChangeBuyersOrdinaryRevision'))
        end = text.index('\n    }', start)
        text = text[:start] + '''        try (var input = getClass().getResourceAsStream("/mappers/petshop/BuyerMapper.xml")) {
            String mapper = new String(input.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            String ordinaryUpdate = mapper.split("<update id=\\"update\\">")[1].split("</update>")[0];
            assertFalse(ordinaryUpdate.contains("WALLET"));
        }''' + text[end:]
        text = text.replace('"jdbc:h2:file:" + directory.resolve("shop") + ";DB_CLOSE_DELAY=-1"', 'shop.restartUrl(directory)')
    if name == 'PetstoreTechnicalServicesTest':
        text = text.replace('"phase="+phase+" service=', '"phase="+phase.toLowerCase(Locale.ROOT)+" service=')
        text = text.replace('com/servpp/service/technical/InvocationTraceService.class', 'com/servpp/generated/InvocationTrace.class')
        text = text.replace('JsonNode result=shop.execute("reserveShopPet",request);',
                            'JsonNode result=shop.execute("reserveShopPet",request);\n        var originalReply = (com.fasterxml.jackson.databind.node.ObjectNode) PetstoreSpring.reply().deepCopy();')
        text = text.replace('messages.clear(); shop.execute("reserveShopPet",retry); assertTrue(PetstoreSpring.wasReplay());',
                            '''messages.clear();
        var repeated = shop.execute("reserveShopPet", retry);
        assertTrue(PetstoreSpring.wasReplay());
        assertEquals(result, repeated);
        originalReply.put("replayed", true);
        assertEquals(originalReply, PetstoreSpring.reply());''')
    (destination / f'{name}.java').write_text(text)

source = (native / 'java' / package / 'PetstoreTestSupport.java').read_text()
start = source.index('    private JsonNode participantNames')
end = source.index('    Object request(', start)
methods = source[start:end]
start = source.index('    JsonNode call(String service')
end = source.index('    java.sql.Connection ledgerConnection()', start)
methods += source[start:end]
start = source.index('    /** A Java test fixture', end)
session = source[start:]
template = (scripts / 'PetstoreTestSupport.java.template').read_text()
(destination / 'PetstoreTestSupport.java').write_text(template.replace('    // NATIVE_TEST_HELPERS', methods + session))

generated = project / 'src/test/java/com/servpp/generated'
generated.mkdir(parents=True, exist_ok=True)
shutil.copy2(scripts / 'PostgresCaseDatabase.java', generated)
for suite in generated.rglob('*TestFixture.java'):
    text = suite.read_text()
    if 'DynamicPropertySource' not in text:
        text = re.sub(r'(abstract class \w+TestFixture \{\n)', r'\1' + '''
    @org.springframework.test.context.DynamicPropertySource
    static void isolatedDatabase(org.springframework.test.context.DynamicPropertyRegistry registry) throws Exception {
        com.servpp.generated.PostgresCaseDatabase.configure(registry);
    }
''', text)
        suite.write_text(text)
