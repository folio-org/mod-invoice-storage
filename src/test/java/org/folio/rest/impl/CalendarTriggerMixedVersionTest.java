package org.folio.rest.impl;

import static org.folio.rest.impl.StorageTestSuite.KAFKA_ENV_VALUE;
import static org.folio.rest.impl.StorageTestSuite.MODULE_VERSION;
import static org.folio.rest.impl.StorageTestSuite.getVertx;
import static org.folio.rest.impl.StorageTestSuite.sendKafkaRecord;
import static org.folio.service.calendar.CalendarTriggerService.MODULE_NAME;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.GroupListing;
import org.folio.kafka.KafkaConfig;
import org.folio.kafka.filtering.TenantEntitlementFilterProperties;
import org.folio.kafka.services.ModuleIdResolver;
import org.folio.rest.jaxrs.model.CalendarTriggerEvent;
import org.folio.rest.tools.utils.ModuleName;
import org.folio.service.calendar.CalendarTriggerService;
import org.folio.verticles.CalendarTriggerConsumerVerticle;
import org.junit.jupiter.api.Test;

import io.vertx.core.Future;
import io.vertx.core.Promise;
import io.vertx.core.http.HttpServer;
import io.vertx.core.json.Json;
import io.vertx.core.json.JsonArray;

public class CalendarTriggerMixedVersionTest extends TestBase {

  private static final String TRIGGER_TOPIC = KAFKA_ENV_VALUE + ".Default.ALL.NOTIFICATION_CALENDAR_TRIGGER";
  private static final long TIMEOUT_MS = 60_000;

  @Test
  void consumerGroupIsTheExactModuleId() throws Exception {
    assertEquals(Set.of("NOTIFICATION_CALENDAR_TRIGGER.mod-invoice-storage-" + MODULE_VERSION),
      awaitModuleGroups(MODULE_NAME + "-" + MODULE_VERSION));
  }

  @Test
  void consumerGroupUsesTheVersionFromPomWhenModuleVersionIsNotSet() throws Exception {
    var verticle = consumerVerticle(new LinkedBlockingQueue<>());
    System.clearProperty(ModuleIdResolver.MODULE_VERSION);
    try {
      await(getVertx().deployVerticle(verticle));

      var moduleId = MODULE_NAME + "-" + ModuleName.getModuleVersion();
      assertEquals(Set.of("NOTIFICATION_CALENDAR_TRIGGER." + moduleId), awaitModuleGroups(moduleId));
    } finally {
      System.setProperty(ModuleIdResolver.MODULE_VERSION, MODULE_VERSION);
      undeploy(verticle);
    }
  }

  @Test
  void moduleDoesNotStartWhenTheTenantFilterIsEnabledWithoutModuleVersion() {
    System.setProperty(TenantEntitlementFilterProperties.ENABLED, "true");
    System.clearProperty(ModuleIdResolver.MODULE_VERSION);
    try {
      Promise<Boolean> started = Promise.promise();
      new InitAPIs().init(getVertx(), getVertx().getOrCreateContext(), started::handle);

      var failure = assertThrows(ExecutionException.class, () -> await(started.future()));
      assertInstanceOf(IllegalStateException.class, failure.getCause());
    } finally {
      System.clearProperty(TenantEntitlementFilterProperties.ENABLED);
      System.setProperty(ModuleIdResolver.MODULE_VERSION, MODULE_VERSION);
    }
  }

  @Test
  void eachVersionProcessesOnlyTheTriggersOfItsTenants() throws Exception {
    var sidecar = startSidecar(Map.of(MODULE_NAME + "-2.0.0", "tenant2", MODULE_NAME + "-3.0.0", "tenant3"));
    var processedByVersion2 = new LinkedBlockingQueue<String>();
    var processedByVersion3 = new LinkedBlockingQueue<String>();
    var version2 = consumerVerticle(processedByVersion2);
    var version3 = consumerVerticle(processedByVersion3);
    try {
      deploy(version2, "2.0.0", sidecar.actualPort());
      deploy(version3, "3.0.0", sidecar.actualPort());

      sendTrigger("tenant3");
      sendTrigger("tenant2");

      assertEquals(Set.of("tenant2"), awaitTenants(processedByVersion2));
      assertEquals(Set.of("tenant3"), awaitTenants(processedByVersion3));
    } finally {
      undeploy(version2);
      undeploy(version3);
      await(sidecar.close());
    }
  }

  private static CalendarTriggerConsumerVerticle consumerVerticle(BlockingQueue<String> processedTenants) {
    var service = mock(CalendarTriggerService.class);
    when(service.processTrigger(any(), any(), any())).thenAnswer(invocation -> {
      processedTenants.add(invocation.<CalendarTriggerEvent>getArgument(0).getTenant());
      return Future.succeededFuture(0);
    });
    var kafkaConfig = KafkaConfig.builder()
      .envId(KAFKA_ENV_VALUE)
      .kafkaHost(System.getProperty("KAFKA_HOST"))
      .kafkaPort(System.getProperty("KAFKA_PORT"))
      .build();
    return new CalendarTriggerConsumerVerticle(kafkaConfig, service);
  }

  private static Set<String> awaitModuleGroups(String moduleId) throws Exception {
    var properties = new Properties();
    properties.put(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG,
      System.getProperty("KAFKA_HOST") + ":" + System.getProperty("KAFKA_PORT"));
    var deadline = System.currentTimeMillis() + TIMEOUT_MS;
    try (var admin = Admin.create(properties)) {
      Set<String> groups;
      do {
        TimeUnit.MILLISECONDS.sleep(200);
        groups = admin.listGroups().all().get(30, TimeUnit.SECONDS).stream()
          .map(GroupListing::groupId)
          .filter(group -> group.contains(moduleId))
          .collect(Collectors.toSet());
      } while (groups.isEmpty() && System.currentTimeMillis() < deadline);
      return groups;
    }
  }

  private static HttpServer startSidecar(Map<String, String> tenantByModuleId) throws Exception {
    return await(getVertx().createHttpServer()
      .requestHandler(request -> {
        var moduleId = request.path().replace("/entitlements/modules/", "");
        request.response().end(JsonArray.of(tenantByModuleId.get(moduleId)).encode());
      })
      .listen(0));
  }

  private static void deploy(CalendarTriggerConsumerVerticle verticle, String moduleVersion, int sidecarPort)
    throws Exception {
    var okapiUrl = System.getProperty(TenantEntitlementFilterProperties.OKAPI_URL);
    System.setProperty(TenantEntitlementFilterProperties.ENABLED, "true");
    System.setProperty(TenantEntitlementFilterProperties.OKAPI_URL, "http://localhost:" + sidecarPort);
    System.setProperty(ModuleIdResolver.MODULE_VERSION, moduleVersion);
    try {
      await(getVertx().deployVerticle(verticle));
    } finally {
      System.clearProperty(TenantEntitlementFilterProperties.ENABLED);
      System.setProperty(TenantEntitlementFilterProperties.OKAPI_URL, okapiUrl);
      System.setProperty(ModuleIdResolver.MODULE_VERSION, MODULE_VERSION);
    }
  }

  private static void undeploy(CalendarTriggerConsumerVerticle verticle) throws Exception {
    if (verticle.deploymentID() != null) {
      await(getVertx().undeploy(verticle.deploymentID()));
    }
  }

  private static void sendTrigger(String tenant) {
    var event = new CalendarTriggerEvent()
      .withId(UUID.randomUUID().toString())
      .withTenant(tenant)
      .withTargetModule(MODULE_NAME)
      .withBusinessDate("2099-03-01")
      .withRules(List.of());
    sendKafkaRecord(TRIGGER_TOPIC, MODULE_NAME, Json.encode(event),
      Map.of("x-okapi-tenant", tenant, "x-folio-target-module", MODULE_NAME));
  }

  /**
   * Waits for the first trigger, then a bit longer to catch a trigger that should have been skipped.
   */
  private static Set<String> awaitTenants(BlockingQueue<String> processedTenants) throws InterruptedException {
    var tenants = new HashSet<String>();
    for (var timeoutMs : List.of(TIMEOUT_MS, 2_000L)) {
      var tenant = processedTenants.poll(timeoutMs, TimeUnit.MILLISECONDS);
      if (tenant != null) {
        tenants.add(tenant);
      }
    }
    return tenants;
  }

  private static <T> T await(Future<T> future) throws Exception {
    return future.toCompletionStage().toCompletableFuture().get(30, TimeUnit.SECONDS);
  }

}
