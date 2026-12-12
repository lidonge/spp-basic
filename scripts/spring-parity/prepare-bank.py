#!/usr/bin/env python3
"""Stage bank acceptance tests which can run against the standalone Spring project."""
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
native = repo / 'examples/demos/bank-deposit/src/test'
package = 'com/servpp/bankdepositdemo'
destination = project / 'src/test/java' / package
destination.mkdir(parents=True, exist_ok=True)
shutil.copytree(native / 'resources', project / 'src/test/resources', dirs_exist_ok=True)
shutil.copy2(scripts / 'BankDepositTestSupport.java', destination)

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

from bank_adapters import adapt

sources = native / 'java' / package
shutil.copy2(sources / 'BankDepositRestartProbe.java', destination)
for source in sorted(sources.glob('*Test.java')):
    name = source.stem
    text = source.read_text()
    text = re.sub(r'^import org\.junit\.(Test|Before|After|\*);\n', '', text, flags=re.M)
    text = text.replace('import static org.junit.Assert.*;', 'import org.junit.jupiter.api.*;\nimport static org.junit.Assert.*;')
    text = re.sub(r'@Test\s*\(timeout\s*=\s*60000\)', '@Test @Timeout(60)', text)
    text = text.replace('java.sql.DriverManager.getConnection(System.getProperty("spp.bankdeposit.datasource-url"))', 'demo.connection()')
    text = text.replace('DriverManager.getConnection(System.getProperty("spp.bankdeposit.datasource-url"))', 'demo.connection()')
    text = text.replace('com.servpp.service.runtime.ExampleServiceFaults.activate', 'SpringFaults.activate')
    text = text.replace('Class.forName("com.servpp.bankdeposit.generated.bankdeposit.model.OpenDepositAccountRequest")',
                        'com.fasterxml.jackson.databind.node.ObjectNode.class')
    if name == 'BankDepositAdmissionBoundaryTest':
        text = text.replace('noTradeRows()', 'noTradeRows(demo)').replace(
            'void noTradeRows(demo)', 'void noTradeRows(BankDepositTestSupport demo)')
    if name == 'BankDepositCalculationTest':
        text = text.replace('com.servpp.service.runtime.AtomicServiceTesting.invokeAtomic(demo.runtime, atomic, request)',
                            'demo.atomic(atomic, request)')
        text = text.replace('demo.runtime.executeGeneratedService(atomic, request)', 'demo.execute(atomic, request)')
        text = text.replace('com.servpp.service.runtime.AtomicServiceTesting\n                    .invokeAtomic(demo.runtime, "bankdeposit.previewDeposit", request)',
                            'demo.atomic("bankdeposit.previewDeposit", request)')
        # NGR S8: the native test calls the GeneratedApp facade (demo.runtime.invokeAtomic / execute).
        text = text.replace('demo.runtime.invokeAtomic(', 'demo.atomic(').replace('demo.runtime.execute(atomic, request)', 'demo.execute(atomic, request)')
    (destination / source.name).write_text(adapt(name, text))

faults = (scripts / 'SpringFaults.java').read_text().replace('package com.servpp.petdemo;', f'package {package.replace("/", ".")};')
(destination / 'SpringFaults.java').write_text(faults)
