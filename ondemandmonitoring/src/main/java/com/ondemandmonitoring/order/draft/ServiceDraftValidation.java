package com.ondemandmonitoring.order.draft;

import static com.ondemandmonitoring.order.objectservice.ObjectServiceContract.*;
import static com.ondemandmonitoring.order.objectservice.ObjectServicePolicy.*;

import java.util.*;

final class ServiceDraftValidation {
  private ServiceDraftValidation() {}

  private static Problem problem(UUID objectId, UUID applicationId, String field, Issue code) {
    return new Problem(Step.SERVICES, objectId, applicationId, field, code);
  }

  private static String normalized(String text) {
    return java.text.Normalizer.normalize(Objects.toString(text,""),java.text.Normalizer.Form.NFC)
        .toLowerCase(Locale.ROOT).replaceAll("(?U)\\s+"," ").strip();
  }

  record FrozenSelection(UUID objectId, UUID applicationId, UUID serviceId, UUID customRequestId) {
    static FrozenSelection of(Application app) {
      return new FrozenSelection(app.objectId(),app.applicationId(),app.serviceId(),app.customRequestId());
    }
  }

  static ValidationResult evaluate(OrderDraft.Body body, OrderDraft saved, Catalog catalog,
      Map<UUID,Set<String>> supported, Set<UUID> outside, Set<FrozenSelection> frozen) {
    var errors = new ArrayList<Problem>();
    var warnings = new ArrayList<Problem>();
    var settings = catalog.settings();
    List<Application> applications = body.v2() ? body.serviceApplications() : List.of();
    List<Application> old = saved != null && saved.body().v2()
        ? saved.body().serviceApplications() : List.of();
    Set<UUID> ids = new HashSet<>();
    for (var item : body.objects()) ids.add(item.id());
    if (body.v2() && body.serviceConfigVersion() != settings.version())
      errors.add(problem(null,null,"serviceConfigVersion",Issue.CONFIG_CHANGED));
    if (ids.isEmpty()) errors.add(problem(null,null,"objects",Issue.SERVICE_REQUIRED));

    Map<UUID,CustomRequest> custom = new HashMap<>();
    Map<UUID,CustomRequest> original = new HashMap<>();
    if (saved!=null && saved.body().v2())
      saved.body().customServiceRequests().forEach(r->original.put(r.requestId(),r));
    Set<UUID> attached = new HashSet<>();
    applications.forEach(a->attached.add(a.customRequestId()));
    if (body.v2()) for (var request : body.customServiceRequests()) {
      var before = original.get(request.requestId());
      if (!settings.allowCustom() || custom.put(request.requestId(),request)!=null
          || request.referenceIds().size()>3
          || (!settings.allowPhotos() && !request.referenceIds().isEmpty()
              && (before==null || !before.referenceIds().containsAll(request.referenceIds())))
          || (request.sourceRequestId()!=null && (before==null
              ? !original.containsKey(request.sourceRequestId())
              : !request.sourceRequestId().equals(before.sourceRequestId())))
          || (!attached.contains(request.requestId()) && !request.referenceIds().isEmpty()))
        errors.add(problem(null,null,"customServiceRequests",Issue.INVALID_SOURCE));
      if (!attached.contains(request.requestId()))
        errors.add(problem(null,null,"customServiceRequests",Issue.SERVICE_REQUIRED));
    }
    Map<UUID,Application> byId = new HashMap<>();
    Map<UUID,Application> previous = new HashMap<>();
    old.forEach(app -> previous.put(app.applicationId(),app));
    boolean allocating=saved!=null && saved.body().v2() && ScopeAllocation.removed(saved.body(),body);
    Map<UUID,List<Application>> byObject = new HashMap<>();
    for (var app : applications) {
      var prior = previous.get(app.applicationId());
      if (!ids.contains(app.objectId()) || byId.putIfAbsent(app.applicationId(),app)!=null
          || (allocating ? !ScopeAllocation.validMove(saved.body(),body,prior,app)
              : prior!=null && (!ScopeAllocation.sameSelection(prior,app)
                  || !prior.objectId().equals(app.objectId())))
          || (!settings.allowPhotos() && !app.referenceIds().isEmpty()
              && (prior==null || !prior.referenceIds().containsAll(app.referenceIds())))
          || (!settings.outputAdvice() && app.outputAdvice())
          || (!settings.checklistAdvice() && app.checklistAdvice())
          || (app.customRequestId()!=null && !custom.containsKey(app.customRequestId())))
        errors.add(problem(app.objectId(),app.applicationId(),"serviceApplications",Issue.INVALID_SOURCE));
      byObject.computeIfAbsent(app.objectId(),k -> new ArrayList<>()).add(app);
    }
    if (ids.containsAll(byObject.keySet())) {
      Set<UUID> oldObjects = new HashSet<>();
      old.forEach(app -> oldObjects.add(app.objectId()));
      var usage = Usage.of(ids,applications);
      var limits = frozen.isEmpty() ? settings.limits().forCustomerDraft() : settings.limits();
      for (var entry : byObject.entrySet()) {
        var group = entry.getValue();
        if (group.size()>1 && !frozen.isEmpty() && group.stream().map(FrozenSelection::of)
            .anyMatch(key -> !frozen.contains(key)))
          errors.add(problem(entry.getKey(),null,"serviceApplications",Issue.LIMIT_EXCEEDED));
      }
      boolean completing = body.step()==OrderDraft.Step.SERVICES_READY;
      int oldRequests = saved!=null && saved.body().v2() ? saved.body().customServiceRequests().size() : 0;
      if (!limits.accepts(Usage.of(oldObjects,old),usage,false)
          || !limits.allows(oldRequests,custom.size(),limits.customPerOrder(),completing))
        errors.add(problem(null,null,"serviceApplications",Issue.LIMIT_EXCEEDED));
      else if (usage.total()>limits.perOrder() || custom.size()>limits.customPerOrder()
          || usage.byObject().values().stream().anyMatch(c ->
              c.total()>limits.perObject() || c.custom()>limits.customPerObject())) {
        var limit = problem(null,null,"serviceApplications",Issue.LIMIT_EXCEEDED);
        if (completing) errors.add(limit);
        else warnings.add(limit);
      }
      if (usage.total()>=limits.warnAt(limits.perOrder()))
        warnings.add(problem(null,null,"serviceApplications",Issue.LIMIT_WARNING));
      if (custom.size()>=limits.warnAt(limits.customPerOrder()))
        warnings.add(problem(null,null,"customServiceRequests",Issue.LIMIT_WARNING));

    }

    Map<Pair,String> reasons = new HashMap<>();
    if (body.v2()) for (var reason : body.pairReasons()) {
      var a = byId.get(reason.a());
      var b = byId.get(reason.b());
      if (a==null || b==null || !reason.objectId().equals(a.objectId())
          || !reason.objectId().equals(b.objectId())
          || a.serviceId()==null || b.serviceId()==null || a.serviceId().equals(b.serviceId())
          || catalog.exception(a.serviceId(),b.serviceId()).map(Rule::action).orElse(null)!=Action.REQUIRE_REASON
          || reasons.put(new Pair(reason.a(),reason.b()),reason.reason())!=null)
        errors.add(problem(reason.objectId(),null,"pairReasons",Issue.INVALID_SOURCE));
    }

    int completed = 0, review = 0;
    Set<UUID> points = new HashSet<>();
    for (var item : body.objects()) {
      int start = errors.size();
      var selected = byObject.getOrDefault(item.id(),List.of());
      if (selected.isEmpty()) errors.add(problem(item.id(),null,"serviceApplications",Issue.SERVICE_REQUIRED));
      var options = catalog.options(item.typeCode());
      Set<UUID> services = new HashSet<>(), requests = new HashSet<>();
      Set<List<String>> content = new HashSet<>();
      Set<String> names = new HashSet<>();
      for (var app : selected) {
        UUID id = app.applicationId();
        if (app.outputIds().size()!=new HashSet<>(app.outputIds()).size()
            || !supported.getOrDefault(app.serviceId(),Set.of()).containsAll(
                app.outputIds().stream().map(UUID::toString).toList()))
          errors.add(problem(item.id(),id,"outputIds",Issue.INVALID_OUTPUT));
        if (app.focusPoints().size()>5)
          errors.add(problem(item.id(),id,"focusPoints",Issue.LIMIT_EXCEEDED));
        Set<Integer> positions = new HashSet<>();
        for (var pt : app.focusPoints()) {
          var before = previous.get(id);
          boolean retained = before!=null && before.focusPoints().stream().anyMatch(p->
              p.id().equals(pt.id()) && p.longitude()==pt.longitude() && p.latitude()==pt.latitude());
          if (!points.add(pt.id()) || !positions.add(pt.position()) || pt.position()<0
              || !Double.isFinite(pt.longitude()) || Math.abs(pt.longitude())>180
              || !Double.isFinite(pt.latitude()) || Math.abs(pt.latitude())>90)
            errors.add(problem(item.id(),id,"focusPoints",Issue.INVALID_POINT));
          else if (outside.contains(pt.id()))
            errors.add(problem(item.id(),id,"focusPoints",retained?Issue.POINT_MOVED:Issue.INVALID_POINT));
        }
        if (app.sourceType()==Source.CUSTOM) {
          if (app.outputIds().isEmpty() && !app.outputAdvice())
            errors.add(problem(item.id(),id,"outputIds",Issue.OUTPUT_REQUIRED));
          if (!requests.add(app.customRequestId()))
            errors.add(problem(item.id(),id,"customRequestId",Issue.DUPLICATE_SERVICE));
          var request = custom.get(app.customRequestId());
          if (request!=null) {
            var name = normalized(request.name());
            var description = normalized(request.description());
            if (!name.isBlank() && !description.isBlank() && !content.add(List.of(name,description)))
              errors.add(problem(item.id(),id,"customRequestId",Issue.DUPLICATE_SERVICE));
            else if (!name.isBlank() && (!names.add(name) || options.stream().anyMatch(o ->
                normalized(o.profile().nameVi()).equals(name) || normalized(o.profile().nameEn()).equals(name))))
              warnings.add(problem(item.id(),id,"customRequestId",Issue.SIMILAR_REQUEST));
          }
          if (request!=null && (request.name()==null || request.name().strip().length()<5
              || request.description()==null || request.description().strip().length()<20))
            errors.add(problem(item.id(),id,"customRequestId",Issue.SERVICE_REQUIRED));
          review++;
          continue;
        }
        if (!services.add(app.serviceId())) {
          errors.add(problem(item.id(),id,"serviceId",Issue.DUPLICATE_SERVICE));
          continue;
        }
        var option = options.stream().filter(o -> o.profile().id().equals(app.serviceId())).findFirst();
        if (option.isEmpty()) {
          errors.add(problem(item.id(),id,"serviceId",Issue.INVALID_SOURCE));
          continue;
        }
        if (option.get().compatibility()==Compatibility.REVIEW_REQUIRED) review++;
        option.get().check(app.reason()).ifPresent(code -> errors.add(
            problem(item.id(),id,code==Issue.REASON_REQUIRED?"reason":"serviceId",code)));
        for (var prior : selected) {
          if (prior==app) break;
          if (prior.serviceId()==null || prior.serviceId().equals(app.serviceId())
              || prior.applicationId().equals(id)) continue;
          var rule = catalog.exception(prior.serviceId(),app.serviceId());
          if (rule.isEmpty()) continue;
          switch (rule.get().action()) {
            case BLOCK -> errors.add(problem(item.id(),id,"serviceId",Issue.COMBINATION_BLOCKED));
            case WARNING -> warnings.add(problem(item.id(),id,"serviceId",Issue.COMBINATION_WARNING));
            case REQUIRE_REASON -> {
              review++;
              if (reasons.getOrDefault(new Pair(prior.applicationId(),id),"").strip().length()<10)
                errors.add(problem(item.id(),id,"pairReasons",Issue.REASON_REQUIRED));
            }
          }
        }
      }
      if (errors.size()==start) completed++;
    }
    return new ValidationResult(errors.isEmpty(),ids.size(),completed,applications.size(),custom.size(),
        errors,warnings,review);
  }
}
