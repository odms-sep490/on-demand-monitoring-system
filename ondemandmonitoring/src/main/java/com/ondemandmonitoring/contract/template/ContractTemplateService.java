package com.ondemandmonitoring.contract.template;

import com.ondemandmonitoring.common.exception.*;
import com.ondemandmonitoring.contract.dto.ContractDownloadResponse;
import com.ondemandmonitoring.order.repository.OrderRepository;
import com.ondemandmonitoring.user.service.AuthenticatedUserResolver;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

@Service
@RequiredArgsConstructor
@Transactional
@PreAuthorize("hasRole('ADMIN')")
public class ContractTemplateService {
  private final ContractTemplateRepository templates;
  private final ContractTemplateStorage storage;
  private final AuthenticatedUserResolver users;
  private final OrderRepository orders;

  @Transactional(readOnly = true)
  public List<ContractTemplate> list() { return templates.list(); }

  @Transactional(readOnly = true)
  public ContractTemplate get(UUID id) { return templates.get(id); }

  public ContractTemplate upload(ContractTemplate.Details details, MultipartFile file, boolean activate) {
    var doc = ContractDocxValidator.validate(file);
    String actor = users.getCurrentUserId();
    UUID id = UUID.randomUUID();
    var location = storage.store(id, doc);
    if (activate) templates.lockPublication();
    templates.insert(id, details, doc, location.bucket(), location.key(), actor);
    templates.event(id, actor, "UPLOAD", null);
    if (activate) publish(id, 0, actor);
    return templates.get(id);
  }

  public ContractTemplate edit(UUID id, long version, ContractTemplate.Details details) {
    String actor = users.getCurrentUserId();
    templates.edit(id, version, details, actor);
    templates.event(id, actor, "EDIT", null);
    return templates.get(id);
  }

  public ContractTemplate activate(UUID id, long version) {
    var draft = templates.get(id);
    if (draft.status() != ContractTemplate.Status.DRAFT || draft.version() != version) throw conflict();
    storage.verify(templates.location(id), draft.fileSize());
    templates.lockPublication();
    publish(id, version, users.getCurrentUserId());
    return templates.get(id);
  }

  private void publish(UUID id, long version, String actor) {
    templates.active(false).ifPresent(old -> retire(old.id(), old.version(), actor));
    templates.activate(id, version, actor);
    templates.event(id, actor, "ACTIVATE", null);
  }

  public ContractTemplate archive(UUID id, long version) {
    templates.lockPublication();
    retire(id, version, users.getCurrentUserId());
    return templates.get(id);
  }

  private void retire(UUID id, long version, String actor) {
    templates.archive(id, version, actor);
    templates.event(id, actor, "ARCHIVE", null);
  }

  public ContractDownloadResponse download(UUID id) {
    var template = templates.get(id);
    return issue(template, null, "Mau-hop-dong-V" + template.versionNumber() + ".docx");
  }

  private static final String ORDER_ACCESS =
      "hasRole('MANAGER') and @orderAuthorizationService.canViewOrder(#orderId)";

  @PreAuthorize(ORDER_ACCESS)
  @Transactional(readOnly = true)
  public Optional<ContractTemplate.Selection> current(String orderId) {
    requireOrder(orderId);
    return templates.active(false).map(ContractTemplate::selection);
  }

  @PreAuthorize(ORDER_ACCESS)
  public ContractDownloadResponse downloadForOrder(String orderId, UUID templateId) {
    String code = requireOrder(orderId);
    var template = templates.active(true).filter(t -> t.id().equals(templateId))
        .orElseThrow(ContractTemplateService::conflict);
    return issue(template, orderId, "Hop-dong-" + code.replaceAll("[^a-zA-Z0-9_-]", "-")
        + "-V" + template.versionNumber() + ".docx");
  }

  private String requireOrder(String orderId) {
    return orders.findById(orderId).map(order -> order.getOrderCode())
        .orElseThrow(() -> new ApiException(ErrorCode.RESOURCE_NOT_FOUND));
  }

  private ContractDownloadResponse issue(ContractTemplate template, String orderId, String name) {
    var response = storage.download(templates.location(template.id()), template.fileSize(), name);
    templates.event(template.id(), users.getCurrentUserId(), "DOWNLOAD_LINK", orderId);
    return response;
  }

  private static ApiException conflict() { return new ApiException(ErrorCode.CONCURRENT_UPDATE); }
}
