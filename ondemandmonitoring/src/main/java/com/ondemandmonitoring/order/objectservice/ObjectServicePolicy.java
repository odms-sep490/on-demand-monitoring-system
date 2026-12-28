package com.ondemandmonitoring.order.objectservice;

import java.util.*;

public final class ObjectServicePolicy {
  private ObjectServicePolicy() {}

  public enum Compatibility { RECOMMENDED, AVAILABLE, REVIEW_REQUIRED, NOT_SUPPORTED }
  public enum Action { WARNING, REQUIRE_REASON, BLOCK }
  public enum Issue {
    MISSING_NAME, MISSING_DESCRIPTION, NO_ACTIVE_TYPE, NO_ACTIVE_CHECKLIST,
    NO_ACTIVE_OUTPUT, CATALOG_INACTIVE, SERVICE_INACTIVE, UNSUPPORTED,
    REASON_REQUIRED, LIMIT_EXCEEDED, LIMIT_WARNING, CONFIG_CHANGED, DRAFT_CONFLICT, INVALID_SOURCE,
    SERVICE_REQUIRED, DUPLICATE_SERVICE, COMBINATION_WARNING, COMBINATION_BLOCKED,
    OUTPUT_REQUIRED, INVALID_OUTPUT, INVALID_POINT, POINT_MOVED, SIMILAR_REQUEST
  }

  public record Limits(int perObject, int perOrder, int customPerObject,
                       int customPerOrder, int warningPercent) {
    public Limits {
      if (perObject < 1 || perObject > 10 || perOrder < 20 || perOrder > 100
          || customPerObject < 1 || customPerObject > Math.min(5, perObject)
          || customPerOrder < 1 || customPerOrder > 20
          || warningPercent < 50 || warningPercent > 95)
        throw new IllegalArgumentException("Invalid object service limits");
    }

    // Customer drafts use one primary service. Historical snapshots retain their original limits.
    public Limits forCustomerDraft() {
      return new Limits(1, perOrder, 1, customPerOrder, warningPercent);
    }

    public void validateForActivation(int objectLimit) {
      if (perOrder < objectLimit || perOrder > 50)
        throw new IllegalArgumentException("Check P2 object limit and verified POI capacity");
    }

    public int warnAt(int limit) {
      return Math.max(1, limit * warningPercent / 100);
    }

    public boolean allows(int before, int after, int limit, boolean completing) {
      return after >= 0 && (after <= limit || (!completing && after <= before));
    }

    public boolean accepts(Usage before, Usage after, boolean completing) {
      if (!allows(before.total(), after.total(), perOrder, completing)
          || !allows(before.distinctCustom(), after.distinctCustom(), customPerOrder, completing))
        return false;
      for (var entry : after.byObject().entrySet()) {
        var old = before.byObject().getOrDefault(entry.getKey(), new Count(0, 0));
        var next = entry.getValue();
        if ((completing && next.total() == 0)
            || !allows(old.total(), next.total(), perObject, completing)
            || !allows(old.custom(), next.custom(), customPerObject, completing)) return false;
      }
      return !completing || !after.byObject().isEmpty();
    }
  }

  public record Count(int total, int custom) {}

  public record Usage(int total, int distinctCustom, Map<UUID, Count> byObject) {
    public static Usage of(Set<UUID> objects, List<ObjectServiceContract.Application> applications) {
      Map<UUID, Count> counts = new HashMap<>();
      objects.forEach(id -> counts.put(id, new Count(0, 0)));
      Set<UUID> requests = new HashSet<>();
      for (var application : applications) {
        UUID id = application.objectId();
        Count count = counts.get(id);
        if (count == null) throw new IllegalArgumentException("Unknown object");
        UUID custom = application.customRequestId();
        if (custom != null) requests.add(custom);
        counts.put(id, new Count(count.total() + 1, count.custom() + (custom == null ? 0 : 1)));
      }
      return new Usage(applications.size(), requests.size(), Map.copyOf(counts));
    }
  }

  // PostgreSQL uuid ordering is unsigned. UUID.compareTo uses signed longs.
  public record Pair(UUID a, UUID b) {
    public Pair {
      int order = a.toString().compareTo(b.toString());
      if (order == 0) throw new IllegalArgumentException("Duplicate service");
      if (order > 0) {
        UUID first = a;
        a = b;
        b = first;
      }
    }
  }

  public record Rule(Action action, String messageVi, String messageEn, boolean active) {}
  public record Link(Compatibility compatibility, int displayOrder, String guidanceVi,
                     String guidanceEn, String reasonVi, String reasonEn, long version) {}
  public record Profile(UUID id, String code, String catalogServiceId, String nameVi,
                        String nameEn, String descriptionVi, String descriptionEn,
                        boolean pilot, boolean active, long version, Set<Issue> blockers) {
    public boolean selectable() {
      return active && blockers.isEmpty();
    }
  }

  public static Set<Issue> blockers(String vi, String en, String descriptionVi,
      String descriptionEn, boolean catalogActive, boolean eligibleType,
      boolean checklist, boolean output) {
    var issues = EnumSet.noneOf(Issue.class);
    if (vi.isBlank() || en.isBlank()) issues.add(Issue.MISSING_NAME);
    if (descriptionVi.isBlank() || descriptionEn.isBlank()) issues.add(Issue.MISSING_DESCRIPTION);
    if (!catalogActive) issues.add(Issue.CATALOG_INACTIVE);
    if (!eligibleType) issues.add(Issue.NO_ACTIVE_TYPE);
    if (!checklist) issues.add(Issue.NO_ACTIVE_CHECKLIST);
    if (!output) issues.add(Issue.NO_ACTIVE_OUTPUT);
    return Set.copyOf(issues);
  }

  public record Option(Profile profile, Compatibility compatibility, boolean configured,
                       int displayOrder) {
    public Optional<Issue> check(String reason) {
      if (!profile.selectable()) return Optional.of(Issue.SERVICE_INACTIVE);
      if (compatibility == Compatibility.NOT_SUPPORTED) return Optional.of(Issue.UNSUPPORTED);
      int length = reason == null ? 0 : reason.strip().length();
      if (compatibility == Compatibility.REVIEW_REQUIRED && (length < 10 || length > 500))
        return Optional.of(Issue.REASON_REQUIRED);
      return Optional.empty();
    }
  }

  public record Settings(long version, UUID defaultServiceId, Limits limits, boolean allowCustom,
                         boolean allowBulk, boolean checklistAdvice, boolean outputAdvice,
                         boolean allowPhotos) {}

  public record Catalog(Settings settings, List<Profile> profiles, Map<String, Map<UUID, Link>> matrix,
                        Map<Pair, Rule> rules) {
    public Optional<Rule> exception(UUID a, UUID b) {
      return Optional.ofNullable(rules.get(new Pair(a, b))).filter(Rule::active);
    }

    public List<Option> options(String type) {
      var links = matrix.getOrDefault(type, Map.of());
      return profiles.stream().map(p -> {
        var link = links.get(p.id());
        if (!p.selectable()) return new Option(p, Compatibility.NOT_SUPPORTED, link != null, Integer.MAX_VALUE);
        if (link != null) return new Option(p, link.compatibility(), true, link.displayOrder());
        boolean fallback = links.isEmpty() && p.id().equals(settings.defaultServiceId());
        return new Option(p, fallback ? Compatibility.RECOMMENDED : Compatibility.REVIEW_REQUIRED,
            false, Integer.MAX_VALUE);
      }).sorted(Comparator.comparing(Option::compatibility).thenComparingInt(Option::displayOrder)
          .thenComparing(o -> o.profile().code())).toList();
    }
  }
}
