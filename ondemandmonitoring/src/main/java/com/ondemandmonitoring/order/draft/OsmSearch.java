package com.ondemandmonitoring.order.draft;

import com.ondemandmonitoring.common.exception.*;
import com.ondemandmonitoring.order.catalog.*;
import com.ondemandmonitoring.order.draft.OsmFeatures.*;
import com.ondemandmonitoring.order.draft.OverpassClient.Cell;
import com.ondemandmonitoring.order.service.MonitoringAreaService;
import com.ondemandmonitoring.review.repository.ReviewRegionPolicyRepository;
import com.ondemandmonitoring.user.service.AuthenticatedUserResolver;
import jakarta.annotation.PreDestroy;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.locationtech.jts.geom.Polygon;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
@Slf4j
@ConditionalOnExpression(
    "${odms.objects.admin-enabled:false} or ${odms.objects.wizard-enabled:false}")
public class OsmSearch {
  private final OsmCache cache;
  private final OverpassClient client;
  private final ObjectCatalogService catalog;
  private final OrderDraftService drafts;
  private final AuthenticatedUserResolver actor;
  private final MonitoringAreaService areas;
  private final ReviewRegionPolicyRepository regions;

  @Value("${OSM_OVERPASS_MAX_CELLS:4}")
  int maxCells = 4;

  @Value("${OSM_OVERPASS_DAILY_LIMIT:800}")
  int daily = 800;

  @Value("${OSM_CIRCUIT_BREAKER_FAILURES:5}")
  int threshold = 5;

  @Value("${OSM_CIRCUIT_BREAKER_SECONDS:120}")
  int cooldown = 120;

  @Value("${OSM_OVERPASS_ENABLED:true}")
  boolean enabled = true;

  private final ThreadPoolExecutor workers =
      new ThreadPoolExecutor(
          2, 2, 30, TimeUnit.SECONDS, new ArrayBlockingQueue<>(10), Thread.ofVirtual().factory());
  private final ScheduledExecutorService timer =
      Executors.newSingleThreadScheduledExecutor(Thread.ofVirtual().factory());
  private final Map<Cell, CompletableFuture<OsmCache.Entry>> pending = new HashMap<>();
  private final Map<Cell, Instant> blocked = new ConcurrentHashMap<>();
  private final Map<UUID, Job> jobs = new ConcurrentHashMap<>();
  private final AtomicLong requests = new AtomicLong(), errors = new AtomicLong();
  private volatile long lastMillis;
  private int consecutive, count;
  private Instant until = Instant.EPOCH;
  private boolean probe;
  private LocalDate day = LocalDate.now(ZoneOffset.UTC);

  record Result(String state, boolean complete, Instant fetchedAt, List<Suggestion> items) {}

  record Job(
      UUID id,
      UUID draft,
      String owner,
      String area,
      long config,
      Instant created,
      CompletableFuture<Result> result) {}

  public record Page(
      UUID jobId,
      String areaVersion,
      String state,
      boolean complete,
      Instant fetchedAt,
      int total,
      List<Suggestion> items,
      long waitSeconds) {}

  private static final Result ERROR = new Result("ERROR", false, null, List.of());

  private static ApiException missing() {
    return new ApiException(ErrorCode.RESOURCE_NOT_FOUND);
  }

  private synchronized boolean permit() {
    var today = LocalDate.now(ZoneOffset.UTC);
    if (!day.equals(today)) {
      count = 0;
      day = today;
    }
    if (Instant.now().isBefore(until) || probe || count >= daily) return false;
    if (consecutive >= threshold) probe = true;
    count++;
    requests.incrementAndGet();
    return true;
  }

  private synchronized void record(OverpassClient.Failure failure) {
    probe = false;
    if (failure == null) {
      consecutive = 0;
      return;
    }
    errors.incrementAndGet();
    if (failure.status == 429) {
      var retryAt = Instant.now().plusSeconds(failure.retryAfter);
      if (retryAt.isAfter(until)) until = retryAt;
    }
    if (failure.status >= 500 || failure.status == 429 || failure.status == 422) {
      if (++consecutive >= threshold) {
        var open = Instant.now().plusSeconds(cooldown);
        if (open.isAfter(until)) until = open;
      }
    }
  }

  private void enqueue(
      Cell cell, CompletableFuture<OsmCache.Entry> future, long deadline, boolean retry) {
    try {
      workers.execute(
          () -> {
            long remaining = deadline - System.currentTimeMillis();
            if (remaining < 1 || !permit()) {
              future.complete(null);
              return;
            }
            long start = System.currentTimeMillis();
            try {
              var data = client.fetch(cell, remaining);
              record(null);
              var cached = cache.save(cell.key(), data, Instant.now());
              blocked.put(cell, Instant.now().plusSeconds(30));
              log.info(
                  "OSM objects={} complete={} ms={}",
                  data.features().size(),
                  data.complete(),
                  System.currentTimeMillis() - start);
              future.complete(cached);
            } catch (OverpassClient.Failure e) {
              record(e);
              log.warn(
                  "OSM provider status={} ms={}", e.status, System.currentTimeMillis() - start);
              int pause = ThreadLocalRandom.current().nextInt(2000, 4001);
              if (!retry && e.retry && deadline > System.currentTimeMillis() + pause + 1000) {
                timer.schedule(
                    () -> enqueue(cell, future, deadline, true), pause, TimeUnit.MILLISECONDS);
                return;
              }
              blocked.put(cell, Instant.now().plusSeconds(e.retryAfter));
              future.complete(null);
            } catch (InterruptedException e) {
              Thread.currentThread().interrupt();
              future.complete(null);
            } catch (RuntimeException e) {
              log.warn("OSM cache failure {}", e.getClass().getSimpleName());
              future.complete(null);
            } finally {
              lastMillis = System.currentTimeMillis() - start;
            }
          });
    } catch (RejectedExecutionException e) {
      future.complete(null);
    }
  }

  private synchronized CompletableFuture<OsmCache.Entry> refresh(Cell cell, long deadline) {
    var existing = pending.get(cell);
    if (existing != null) return existing;
    if (pending.size() >= 12 || Instant.now().isBefore(blocked.getOrDefault(cell, Instant.EPOCH)))
      return CompletableFuture.completedFuture(null);
    var f = new CompletableFuture<OsmCache.Entry>();
    pending.put(cell, f);
    f.whenComplete(
        (v, e) -> {
          synchronized (this) {
            pending.remove(cell, f);
          }
        });
    enqueue(cell, f, deadline, false);
    return f;
  }

  private CompletableFuture<Result> lookup(
      Polygon area, ObjectCatalog config, boolean force, boolean customerSearch) {
    var cells = Cell.cells(area.getEnvelopeInternal(), Math.clamp(maxCells, 1, 9));
    if (cells.isEmpty())
      return CompletableFuture.completedFuture(new Result("LIMIT", false, null, List.of()));
    long deadline = System.currentTimeMillis() + 45000;
    var all = new ArrayList<CompletableFuture<OsmCache.Entry>>();
    var fallback = new java.util.concurrent.atomic.AtomicBoolean();
    for (var cell : cells) {
      var now = Instant.now();
      var entry = cache.load(cell.key(), now);
      if (entry != null && !force) {
        all.add(CompletableFuture.completedFuture(entry));
        if (!now.isBefore(entry.fresh())) refresh(cell, deadline);
      } else
        all.add(
            refresh(cell, deadline)
                .thenApply(
                    v -> {
                      if (v == null && entry != null) fallback.set(true);
                      return v == null ? entry : v;
                    }));
    }
    return CompletableFuture.allOf(all.toArray(CompletableFuture[]::new))
        .thenApplyAsync(
            ignored -> {
              var merged = new LinkedHashMap<String, Feature>();
              Instant fetched = null;
              boolean stale = fallback.get(), complete = true;
              for (var f : all) {
                var entry = f.join();
                if (entry == null) {
                  complete = false;
                  continue;
                }
                if (fetched == null || entry.fetched().isBefore(fetched)) fetched = entry.fetched();
                stale |= !Instant.now().isBefore(entry.fresh());
                var data = entry.read();
                complete &= data.complete();
                for (var feature : data.features()) {
                  if (merged.size() >= 2000) {
                    complete = false;
                    break;
                  }
                  merged.putIfAbsent(feature.key(), feature);
                }
              }
              if (fetched == null) return ERROR;
              var matches =
                  OsmFeatures.filter(
                      new Data(List.copyOf(merged.values()), complete), area, config, customerSearch);
              if (matches.size() > 300) complete = false;
              var state =
                  stale ? "STALE" : !complete ? "PARTIAL" : matches.isEmpty() ? "EMPTY" : "READY";
              return new Result(state, complete, fetched, matches.stream().limit(300).toList());
            },
            Thread::startVirtualThread)
        .completeOnTimeout(
            ERROR, Math.max(1, deadline - System.currentTimeMillis()), TimeUnit.MILLISECONDS)
        .exceptionally(e -> ERROR);
  }

  private synchronized long waitTime(Job job) {
    return Math.max(
        0,
        Duration.between(
                    Instant.now(), Collections.max(List.of(until, job.created.plusSeconds(30))))
                .toSeconds()
            + 1);
  }

  private String hash(Polygon g) {
    return DraftGeometry.digest(g.norm().toText());
  }

  public Page start(UUID draft, boolean force) {
    var body = drafts.get(draft).body();
    var area = MonitoringAreaService.parse(body.area().coverageArea());
    areas.checkRegion(area).warning();
    var conf = catalog.catalog();
    if (body.catalogVersion() != conf.version())
      throw new ApiException(ErrorCode.CONCURRENT_UPDATE);
    return page(create(draft, area, conf, force), 0, null, "", false, conf);
  }

  public Page proposal(Polygon area, UUID job, int index) {
    var config = catalog.catalog();
    var current = job == null ? create(null, area, config, false) : own(null, job);
    if (!current.area.equals(hash(area)) || current.config != config.version())
      throw new ApiException(ErrorCode.CONCURRENT_UPDATE);
    return page(current, index, null, "", false, config);
  }

  public boolean matchesProposal(Polygon area, UUID job, String key, String type, Polygon shape) {
    var current = own(null, job);
    var config = catalog.catalog();
    return enabled && config.settings().osmEnabled() && current.config == config.version()
        && current.area.equals(hash(area)) && current.result.getNow(ERROR).items.stream()
        .anyMatch(s -> s.key().equals(key) && s.typeCode().equals(type)
            && !OsmFeatures.hidden(s, config.settings())
            && MonitoringAreaService.parse(s.geometry()).equalsTopo(shape));
  }

  private synchronized Job create(UUID draft, Polygon area, ObjectCatalog config, boolean force) {
    String owner = actor.getCurrentUserId(), key = hash(area);
    expire();
    var now = Instant.now();
    if (!enabled || !config.settings().osmEnabled())
      return new Job(
          UUID.randomUUID(),
          draft,
          owner,
          key,
          config.version(),
          now,
          CompletableFuture.completedFuture(new Result("DISABLED", false, null, List.of())));
    for (var j : jobs.values())
      if (j.owner.equals(owner)
          && j.area.equals(key)
          && Objects.equals(j.draft, draft)
          && config.version() == j.config) {
        if (!j.result.isDone() || waitTime(j) > 0) return j;
        jobs.remove(j.id);
      }
    if (jobs.size() >= 32)
      jobs.values().stream()
          .filter(j -> j.result.isDone())
          .min(Comparator.comparing(Job::created))
          .ifPresent(j -> jobs.remove(j.id));
    DraftGeometry.require(jobs.size() < 32, "Hệ thống đang bận. Vui lòng tự vẽ hoặc thử lại sau.");
    var j =
        new Job(
            UUID.randomUUID(),
            draft,
            owner,
            key,
            config.version(),
            now,
            lookup(area, config, force, draft != null));
    jobs.put(j.id, j);
    return j;
  }

  private Job own(UUID draft, UUID jobId) {
    var j = jobs.get(jobId);
    if (j == null
        || !j.owner.equals(actor.getCurrentUserId())
        || !Objects.equals(j.draft, draft)
        || j.created.plusSeconds(900).isBefore(Instant.now())) throw missing();
    if (draft != null
        && !hash(MonitoringAreaService.parse(drafts.get(draft).body().area().coverageArea()))
            .equals(j.area)) throw new ApiException(ErrorCode.CONCURRENT_UPDATE);
    return j;
  }

  public void cancel(UUID draft, UUID jobId) {
    jobs.remove(jobId, own(draft, jobId));
  }

  public Page poll(UUID draft, UUID jobId, int page, String type, String text, boolean minor) {
    var j = own(draft, jobId);
    var config = catalog.catalog();
    if (j.config != config.version()) throw new ApiException(ErrorCode.CONCURRENT_UPDATE);
    return page(j, page, type, text, minor, config);
  }

  private Page page(
      Job j, int page, String type, String text, boolean minor, ObjectCatalog config) {
    var r = j.result.getNow(new Result("SEARCHING", false, null, List.of()));
    var filtered =
        r.items.stream()
            .filter(s -> minor || !OsmFeatures.hidden(s, config.settings()))
            .filter(s -> type == null || type.isBlank() || s.typeCode().equals(type))
            .filter(
                s ->
                    s.name()
                        .toLowerCase(Locale.ROOT)
                        .contains(text.trim().toLowerCase(Locale.ROOT)))
            .toList();
    return new Page(
        j.id,
        j.area,
        r.state,
        r.complete,
        r.fetchedAt,
        filtered.size(),
        filtered.stream().skip(Math.max(0L, page * 20L)).limit(20).toList(),
        waitTime(j));
  }

  public OrderDraft select(UUID draft, UUID jobId, String key, long version, boolean english, boolean clip) {
    var j = own(draft, jobId);
    var config = catalog.catalog();
    if (!enabled || !config.settings().osmEnabled() || j.config != config.version())
      throw new ApiException(ErrorCode.CONCURRENT_UPDATE);
    var r = j.result.getNow(ERROR);
    var suggestion =
        r.items.stream()
            .filter(s -> s.key().equals(key))
            .findFirst()
            .orElseThrow(OsmSearch::missing);
    return drafts.select(draft, version, suggestion, r.fetchedAt, english, clip);
  }

  public Page prepare(String code, boolean force, Double lat, Double lon) {
    var r = regions.findByCode(code).filter(x -> x.isActive()).orElseThrow(OsmSearch::missing);
    var conf = catalog.catalog();
    var region = r.getServiceArea();
    if (lat != null || lon != null) {
      DraftGeometry.require(
          lat != null
              && lon != null
              && Double.isFinite(lat)
              && Double.isFinite(lon)
              && region.covers(
                  region
                      .getFactory()
                      .createPoint(new org.locationtech.jts.geom.Coordinate(lon, lat))),
          "Điểm phải nằm trong vùng đã chọn.");
      double x = Math.floor(lon * 100) / 100, y = Math.floor(lat * 100) / 100;
      region =
          (Polygon)
              region
                  .getFactory()
                  .toGeometry(
                      new org.locationtech.jts.geom.Envelope(
                          x + 1e-9, x + .01 - 1e-9, y + 1e-9, y + .01 - 1e-9));
    }
    return page(create(null, region, conf, force), 0, null, "", true, conf);
  }

  public synchronized Map<String, Object> health() {
    var result = new LinkedHashMap<>(cache.stats());
    result.put("requests", requests.get());
    result.put("errors", errors.get());
    result.put("lastMillis", lastMillis);
    result.put("openUntil", until);
    result.put("enabled", enabled && catalog.catalog().settings().osmEnabled());
    result.put(
        "regions",
        regions.findAllByActiveTrueOrderByPriorityDescCodeAsc().stream()
            .map(r -> Map.of("code", r.getCode(), "name", r.getName()))
            .toList());
    return result;
  }

  @Scheduled(fixedDelay = 60000)
  public void expire() {
    var now = Instant.now();
    jobs.values().removeIf(j -> j.created.plusSeconds(900).isBefore(now));
    blocked.values().removeIf(t -> t.isBefore(now));
  }

  @PreDestroy
  public void close() {
    workers.shutdownNow();
    timer.shutdownNow();
  }
}
