package example.technical;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.service.jdbc.DriverManagerJdbcDataSource;
import com.servpp.service.runtime.GeneratedApplicationDeployment;
import com.servpp.service.runtime.LocalGeneratedServiceRuntime;
import com.servpp.service.server.DefaultServiceContainer;
import example.generated.ledger.model.*;
import java.math.BigDecimal;
import java.util.UUID;
import java.util.function.Function;
import org.junit.Test;
import static org.junit.Assert.*;

/** An explicitly bound blank key part is queried the same way on an entity, a role and a multi-take role. */
public class BlankKeyTariffTest {
    private BigDecimal run(String service, Object request, Function<Object, BigDecimal> answer) throws Exception {
        String property = "spp.basic-ledger.datasource-url";
        String url = "jdbc:h2:mem:tariff_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1";
        var source = new DriverManagerJdbcDataSource("org.h2.Driver", url, null, null);
        var runtime = LocalGeneratedServiceRuntime.jsonSnapshots(source, new ObjectMapper().findAndRegisterModules(), ignored -> null);
        var container = DefaultServiceContainer.getInstance();
        String previous = System.setProperty(property, url);
        container.clear();
        try {
            GeneratedApplicationDeployment.install(runtime, "basicLedger");
            try (var connection = source.getConnection(); var seed = connection.createStatement()) {
                seed.executeUpdate("INSERT INTO TARIFFS(tier, region, factor) VALUES ('', '01', 1.5), ('02', '01', 2.5)");
                seed.executeUpdate("INSERT INTO SURCHARGES(tier, factor) VALUES ('', 1.5), ('02', 2.5)");
            }
            runtime.executeGeneratedService("ledger." + service, request);
            return answer.apply(request);
        } finally {
            container.clear();
            if (previous == null) System.clearProperty(property);
            else System.setProperty(property, previous);
        }
    }

    @Test public void entityParticipantFindsTheBlankKeyRow() throws Exception {
        var request = new TariffByEntityRequest().regionOnly(new RegionOnly().region("01")).tariff(new Tariff()).answer(new TariffAnswer());
        assertEquals(0, new BigDecimal("1.5").compareTo(run("tariffByEntity", request, r -> ((TariffByEntityRequest) r).getAnswer().getFactor())));
    }

    @Test public void roleParticipantFindsTheBlankKeyRow() throws Exception {
        var request = new TariffByRoleRequest().single(new Single()).answer(new TariffAnswer());
        assertEquals(0, new BigDecimal("1.5").compareTo(run("tariffByRole", request, r -> ((TariffByRoleRequest) r).getAnswer().getFactor())));
    }

    @Test public void multiTakeRoleFindsTheBlankKeyRow() throws Exception {
        var request = new TariffByMultiTakeRoleRequest().regionOnly(new RegionOnly().region("01")).chosen(new Chosen()).answer(new TariffAnswer());
        assertEquals(0, new BigDecimal("1.5").compareTo(run("tariffByMultiTakeRole", request, r -> ((TariffByMultiTakeRoleRequest) r).getAnswer().getFactor())));
    }
}
