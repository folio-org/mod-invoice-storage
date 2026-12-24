package org.folio.service.audit;

import java.util.Date;
import java.util.Map;

import org.folio.kafka.KafkaConfig;
import org.folio.kafka.KafkaTopicNameHelper;
import org.folio.kafka.SimpleKafkaProducerManager;
import org.folio.kafka.services.KafkaProducerRecordBuilder;
import org.folio.rest.jaxrs.model.EventTopic;
import org.folio.rest.jaxrs.model.Invoice;
import org.folio.rest.jaxrs.model.InvoiceAuditEvent;
import org.folio.rest.jaxrs.model.InvoiceLineAuditEvent;
import org.folio.rest.jaxrs.model.InvoiceLine;
import org.folio.rest.jaxrs.model.Metadata;
import org.folio.rest.jaxrs.model.Voucher;
import org.folio.rest.jaxrs.model.VoucherAuditEvent;
import org.folio.rest.tools.utils.TenantTool;

import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.kafka.client.producer.KafkaProducer;
import io.vertx.kafka.client.producer.KafkaProducerRecord;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;

@Log4j2
@RequiredArgsConstructor
public class AuditEventProducer {

  private final KafkaConfig kafkaConfig;

  /**
   * Sends event for invoice change(Create, Edit) to kafka.
   * InvoiceId is used as partition key to send all events for particular invoice to the same partition.
   *
   * @param eventId         the id of the outbox row, the same every time the row is sent
   * @param invoice         the event payload (post-edit state)
   * @param originalInvoice the pre-edit invoice state; null for Create
   * @param eventAction     the event action
   * @param okapiHeaders    the okapi headers
   * @return future with true if sending was success or failed future in another case
   */
  public Future<Void> sendInvoiceEvent(String eventId, Invoice invoice, Invoice originalInvoice,
                                       InvoiceAuditEvent.Action eventAction, Map<String, String> okapiHeaders) {
    var event = getAuditEvent(eventId, invoice, originalInvoice, eventAction);
    log.info("sendInvoiceEvent:: Sending event with id: {} and invoiceId: {} to Kafka", event.getId(), invoice.getId());
    return sendToKafka(EventTopic.ACQ_INVOICE_CHANGED, event.getInvoiceId(), event, okapiHeaders)
      .onFailure(t -> log.warn("sendInvoiceEvent:: Failed to send event with id: {} and invoiceId: {} to Kafka", event.getId(), invoice.getId(), t));
  }

  /**
   * Sends event for invoice line change(Create, Edit) to kafka.
   * InvoiceLineId is used as partition key to send all events for particular invoice line to the same partition.
   *
   * @param eventId             the id of the outbox row, the same every time the row is sent
   * @param invoiceLine         the event payload (post-edit state)
   * @param originalInvoiceLine the pre-edit invoice line state; null for Create
   * @param invoice             the parent invoice; null for outbox rows written before it was captured
   * @param eventAction         the event action
   * @param okapiHeaders        the okapi headers
   * @return future with true if sending was success or failed future in another case
   */
  public Future<Void> sendInvoiceLineEvent(String eventId, InvoiceLine invoiceLine, InvoiceLine originalInvoiceLine, Invoice invoice,
                                           InvoiceLineAuditEvent.Action eventAction, Map<String, String> okapiHeaders) {
    var event = getAuditEvent(eventId, invoiceLine, originalInvoiceLine, invoice, eventAction);
    log.info("sendInvoiceLineEvent:: Sending event with id: {} and invoiceLineId: {} to Kafka", event.getId(), invoiceLine.getId());
    return sendToKafka(EventTopic.ACQ_INVOICE_LINE_CHANGED, event.getInvoiceLineId(), event, okapiHeaders)
      .onFailure(t -> log.error("sendInvoiceLineEvent:: Failed to send event with id: {} and invoiceLineId: {} to Kafka", event.getId(), invoiceLine.getId(), t));
  }

  /**
   * Sends event for voucher change(Create, Edit) to kafka.
   * VoucherId is used as partition key to send all events for particular voucher to the same partition.
   *
   * @param eventId         the id of the outbox row, the same every time the row is sent
   * @param voucher         the event payload (post-edit state)
   * @param originalVoucher the pre-edit voucher state; null for Create
   * @param eventAction     the event action
   * @param okapiHeaders    the okapi headers
   * @return future with true if sending was success or failed future in another case
   */
  public Future<Void> sendVoucherEvent(String eventId, Voucher voucher, Voucher originalVoucher,
                                       VoucherAuditEvent.Action eventAction, Map<String, String> okapiHeaders) {
    var event = getAuditEvent(eventId, voucher, originalVoucher, eventAction);
    log.info("sendVoucherEvent:: Sending event with id: {} and voucherId: {} to Kafka", event.getId(), voucher.getId());
    return sendToKafka(EventTopic.ACQ_VOUCHER_CHANGED, event.getVoucherId(), event, okapiHeaders)
      .onFailure(t -> log.error("sendVoucherEvent:: Failed to send event with id: {} and voucherId: {} to Kafka", event.getId(), voucher.getId(), t));
  }

  InvoiceAuditEvent getAuditEvent(String eventId, Invoice invoice, Invoice originalInvoice, InvoiceAuditEvent.Action eventAction) {
    var event = new InvoiceAuditEvent()
      .withId(eventId)
      .withAction(eventAction)
      .withInvoiceId(invoice.getId())
      .withEventDate(new Date())
      .withActionDate(invoice.getMetadata().getUpdatedDate())
      .withUserId(invoice.getMetadata().getUpdatedByUserId())
      .withInvoiceSnapshot(invoice);
    if (originalInvoice != null) {
      restoreCreationMetadata(invoice.getMetadata(), originalInvoice.getMetadata());
      event.setOriginalInvoiceSnapshot(originalInvoice);
    }
    return event;
  }

  InvoiceLineAuditEvent getAuditEvent(String eventId, InvoiceLine invoiceLine, InvoiceLine originalInvoiceLine, Invoice invoice,
                                      InvoiceLineAuditEvent.Action eventAction) {
    var event = new InvoiceLineAuditEvent()
      .withId(eventId)
      .withAction(eventAction)
      .withInvoiceId(invoiceLine.getInvoiceId())
      .withInvoiceLineId(invoiceLine.getId())
      .withInvoiceSnapshot(invoice)
      .withEventDate(new Date())
      .withActionDate(invoiceLine.getMetadata().getUpdatedDate())
      .withUserId(invoiceLine.getMetadata().getUpdatedByUserId())
      .withInvoiceLineSnapshot(invoiceLine);
    if (originalInvoiceLine != null) {
      restoreCreationMetadata(invoiceLine.getMetadata(), originalInvoiceLine.getMetadata());
      event.setOriginalInvoiceLineSnapshot(originalInvoiceLine);
    }
    return event;
  }

  VoucherAuditEvent getAuditEvent(String eventId, Voucher voucher, Voucher originalVoucher, VoucherAuditEvent.Action eventAction) {
    var event = new VoucherAuditEvent()
      .withId(eventId)
      .withAction(eventAction)
      .withVoucherId(voucher.getId())
      .withEventDate(new Date())
      .withActionDate(voucher.getMetadata().getUpdatedDate())
      .withUserId(voucher.getMetadata().getUpdatedByUserId())
      .withVoucherSnapshot(voucher);
    if (originalVoucher != null) {
      restoreCreationMetadata(voucher.getMetadata(), originalVoucher.getMetadata());
      event.setOriginalVoucherSnapshot(originalVoucher);
    }
    return event;
  }

  /**
   * Restores the creation fields on an edited entity's snapshot. The PUT body reaches us with metadata RMB
   * stamped from the request headers, so its createdDate/createdByUserId describe the edit rather than the
   * original create
   */
  private void restoreCreationMetadata(Metadata snapshot, Metadata original) {
    if (snapshot == null || original == null) {
      return;
    }
    snapshot.withCreatedDate(original.getCreatedDate())
      .withCreatedByUserId(original.getCreatedByUserId());
  }

  private Future<Void> sendToKafka(EventTopic eventTopic, String key, Object eventPayload, Map<String, String> okapiHeaders) {
    var tenantId = TenantTool.tenantId(okapiHeaders);
    var topicName = buildTopicName(kafkaConfig.getEnvId(), tenantId, eventTopic.value());
    KafkaProducerRecord<String, String> kafkaProducerRecord = new KafkaProducerRecordBuilder<String, Object>(tenantId)
      .key(key)
      .value(eventPayload)
      .topic(topicName)
      .propagateOkapiHeaders(okapiHeaders)
      .build();

    var producerManager = new SimpleKafkaProducerManager(Vertx.currentContext().owner(), kafkaConfig);
    KafkaProducer<String, String> producer = producerManager.createShared(topicName);
    return producer.send(kafkaProducerRecord)
      .onSuccess(s -> log.info("sendToKafka:: Event for {} with id '{}' has been sent to kafka topic '{}'", eventTopic, key, topicName))
      .onFailure(t -> log.error("Failed to send event for {} with id '{}' to kafka topic '{}'", eventTopic, key, topicName, t))
      .onComplete(reply -> producer.end().onComplete(v -> producer.close()))
      .mapEmpty();
  }

  private String buildTopicName(String envId, String tenantId, String eventType) {
    return KafkaTopicNameHelper.formatTopicName(envId, KafkaTopicNameHelper.getDefaultNameSpace(), tenantId, eventType);
  }

}
