package com.servpp.generator.openapi;

import com.servpp.generator.GeneratorUtil;
import org.junit.Test;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class CommunityDiagnosticsGeneratorTest {
    @Test
    public void appScopeIncludesExplicitAndDefaultLocalServicesInDeploymentRegistry() throws Exception {
        Path sourceDir = Files.createTempDirectory("spp-app-scope-deployment");
        Path yamlDir = Files.createTempDirectory("spp-app-scope-deployment-yaml");
        Path javaDir = Files.createTempDirectory("spp-app-scope-deployment-java");
        Files.writeString(sourceDir.resolve("commerce.spp"), """
                domain commerce;

                Entity Customer short customer{
                    String membershipNumber;
                }

                atomic query queryCustomer(Customer);
                atomic query helperCustomer(Customer);
                """);
        Files.writeString(sourceDir.resolve("commerce.app"), """
                domain commerce;

                header baseIn{ notnull String messageId; }
                header baseOut{ notnull String appId(Default = "commerce"); }

                scope{
                    local (in baseIn, out baseOut){
                        queryCustomer;
                    }
                }

                services{
                    queryCustomer { }
                    helperCustomer{
                    }
                }
                """);

        GeneratorUtil.execute(sourceDir.toFile(), yamlDir.toFile(), javaDir.toFile(),
                "com.servpp.openapi");

        Path servicesProperties = javaDir.getParent().resolve("resources/META-INF/spp/services.properties");
        String services = Files.readString(servicesProperties);
        assertTrue(services, services.contains(
                "queryCustomer=com.servpp.openapi.commerce.service.SimpleQueryCustomer"));
        assertTrue(services, services.contains("helperCustomer=com.servpp.openapi.commerce.service.SimpleHelperCustomer"));

        String yaml = Files.readString(yamlDir.resolve("commerce.spp.yaml"));
        assertFalse(yaml, yaml.contains("/commerce/queryCustomer"));
        assertFalse(yaml, yaml.contains("/commerce/helperCustomer"));

        assertTrue(new File(javaDir.toFile(),
                "com/servpp/openapi/commerce/handler/HelperCustomer.java").isFile());
        assertTrue(new File(javaDir.toFile(),
                "com/servpp/openapi/commerce/service/SimpleHelperCustomer.java").isFile());
    }


    private static String rejected(String spp, String app) throws Exception {
        return rejected(spp, app, null);
    }

    private static String rejected(String spp, String app, String phy) throws Exception {
        Path sourceDir = Files.createTempDirectory("spp-community-diag");
        Path yamlDir = Files.createTempDirectory("spp-community-diag-yaml");
        Path javaDir = Files.createTempDirectory("spp-community-diag-java");
        Files.writeString(sourceDir.resolve("pricing.spp"), spp);
        Files.writeString(sourceDir.resolve("pricing.app"), app);
        if (phy != null) Files.writeString(sourceDir.resolve("pricing.phy"), phy);
        try {
            GeneratorUtil.execute(sourceDir.toFile(), yamlDir.toFile(), javaDir.toFile(), "com.servpp.openapi");
        } catch (Exception failure) {
            StringBuilder text = new StringBuilder();
            for (Throwable t = failure; t != null; t = t.getCause()) text.append(t.getMessage()).append('\n');
            return text.toString();
        }
        throw new AssertionError("generation should have been rejected");
    }

    private static final String SPP = """
            domain pricing;

            Entity Product short product{
                String productCode;
            }

            atomic query queryProduct(Product);
            atomic update reserveProduct(Product);
            atomic update releaseProduct(Product);
            """;

    /** NGR S6: the DTM/Seata transaction coordinators and TCC stores are Enterprise; Community rejects them at generation. */
    @Test
    public void phyTransactionCoordinatorIsRejectedAtGenerationTime() throws Exception {
        String message = rejected(SPP, """
                domain pricing;
                scope{
                    local{ queryProduct; reserveProduct; releaseProduct; }
                }
                """, """
                domain pricing;
                phy{
                    backend orders{
                        adapter localJdbc;
                        config coordinator = "dtm";
                        config dtmServer = "http://dtm.example.test";
                        config tccBranchStore = "com.servpp.service.transaction.JdbcTccBranchStore";
                    }
                }
                """);
        assertTrue(message, message.contains("Community native target does not generate transaction coordinator dtm on PHY backend orders"));
        assertTrue(message, message.contains("Community native target does not generate PHY tccBranchStore on backend orders"));
    }

    @Test
    public void remoteScopeIsRejectedAtGenerationTime() throws Exception {
        String message = rejected(SPP, """
                domain pricing;
                scope{
                    remote{ queryProduct; }
                    local{ reserveProduct; releaseProduct; }
                }
                """);
        assertTrue(message, message.contains("Community native target does not generate remote scope on queryProduct"));
    }

    @Test
    public void appCompensationRuleIsRejectedAtGenerationTime() throws Exception {
        String message = rejected(SPP, """
                domain pricing;
                scope{
                    local{
                        queryProduct;
                        at resource(reservations) snapshot(product.productCode) compensate(releaseProduct) reserveProduct;
                        at resource(releases) snapshot(product.productCode) releaseProduct;
                    }
                }
                """);
        assertTrue(message, message.contains(
                "Community native target does not generate APP compensation rules on reserveProduct (Enterprise feature)"));
    }
}
